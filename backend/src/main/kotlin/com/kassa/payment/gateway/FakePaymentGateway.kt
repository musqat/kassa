package com.kassa.payment.gateway

import java.time.Clock
import java.time.Instant
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty
import org.springframework.context.annotation.Profile
import org.springframework.stereotype.Component

// 대행사 대신 메모리로 결제를 흉내 낸다. 배포 프로파일에는 올리지 않는다
// 토스를 고르면 빈이 올라오지 않는다. 둘 다 올라오면 주입할 구현체가 둘이라 뜨지 않는다
@Component
@Profile("local", "test")
@ConditionalOnProperty(name = ["app.payment.gateway"], havingValue = "fake", matchIfMissing = true)
class FakePaymentGateway(private val clock: Clock) : PaymentGateway {

    enum class Outcome {
        SUCCESS,

        /** 승인 안 됨이 확실한 실패 */
        FAIL,

        /** 결과를 모르는 실패 */
        TIMEOUT,

        /** 승인 없이 입금 대기로 끝나는 응답 */
        WAITING,
    }

    private val registered = ConcurrentHashMap<String, Long>()
    private val payments = ConcurrentHashMap<String, GatewayPayment>()

    // 주문번호 → 취소 시각
    private val canceledAt = ConcurrentHashMap<String, Instant>()

    // 멱등키 → 그때 돌려준 결과. 같은 키로 다시 부르면 이 값을 그대로 준다
    private val byKey = ConcurrentHashMap<String, GatewayPayment>()

    /** 다음 승인을 어떻게 끝낼지 */
    @Volatile
    var nextResult: Outcome = Outcome.SUCCESS

    /** 승인 요청 금액을 이 값으로 바꾼다. 금액 불일치용 */
    @Volatile
    var amountOverride: Long? = null

    /** 남은 취소 실패 횟수 */
    @Volatile
    var cancelFailCount: Int = 0

    /** 금액 사전 등록을 실패시킨다 */
    @Volatile
    var preRegisterFails: Boolean = false

    private val held = AtomicReference<Hold?>(null)

    /** 승인 요청을 받은 횟수 */
    val confirmCalls = AtomicInteger()

    /** 풀어 줄 때까지 붙잡을 다음 승인. 동시 승인 재현용 */
    fun holdNextConfirm(): Hold = Hold().also { held.set(it) }

    /** 주문번호별 결제 금액 저장 */
    override fun preRegister(orderNo: String, amount: Long) {
        if (preRegisterFails) {
            throw GatewayException("금액을 등록하지 못했습니다", "FAKE_PRE_REGISTER")
        }

        registered[orderNo] = amount
    }

    /** 승인. 등록 금액과 대조한 뒤 PAID 결제 생성 */
    override fun confirmPayment(
        orderNo: String,
        amount: Long,
        idempotencyKey: String,
        approvalToken: String?,
    ): GatewayPayment {
        confirmCalls.incrementAndGet()
        held.getAndSet(null)?.pass()

        // 같은 키로 다시 오면 처리하지 않고 먼저 준 답을 그대로 준다
        byKey[idempotencyKey]?.let { return it }

        val already = payments[orderNo]
        if (already?.status == GatewayStatus.PAID) {
            throw AlreadyPaidException(already)
        }

        when (nextResult) {
            Outcome.TIMEOUT -> throw GatewayTimeoutException("응답이 없습니다")
            Outcome.FAIL -> throw GatewayException("승인이 거절됐습니다", "FAKE_DECLINED")
            Outcome.WAITING -> {
                val waiting = paid(orderNo, amount, Instant.now(clock)).copy(status = GatewayStatus.READY, approvedAt = null)
                payments[orderNo] = waiting
                return waiting
            }
            Outcome.SUCCESS -> Unit
        }

        val requested = amountOverride ?: amount
        val expected = registered[orderNo]
        if (expected != null && expected != requested) {
            throw GatewayException("등록 금액과 다릅니다: $expected != $requested", "FAKE_AMOUNT")
        }

        val payment = paid(orderNo, requested, Instant.now(clock))
        payments[orderNo] = payment
        byKey[idempotencyKey] = payment
        return payment
    }

    /** PAID 결제를 CANCELED 로 변경 */
    override fun cancelPayment(orderNo: String, amount: Long, idempotencyKey: String): GatewayPayment {
        if (cancelFailCount > 0) {
            cancelFailCount -= 1
            throw GatewayException("취소하지 못했습니다", "FAKE_CANCEL")
        }

        val paid = payments[orderNo]
        // 이미 취소된 결제는 그대로 돌려줌
        if (paid?.status == GatewayStatus.CANCELED) {
            return paid
        }
        if (paid == null || paid.status != GatewayStatus.PAID) {
            throw GatewayException("취소할 결제가 없습니다", "FAKE_NOT_PAID")
        }

        val canceled = paid.copy(status = GatewayStatus.CANCELED)
        payments[orderNo] = canceled
        canceledAt[orderNo] = Instant.now(clock)
        return canceled
    }

    /** 주문번호로 결제 조회 */
    override fun getPayment(orderNo: String): GatewayPayment? = payments[orderNo]

    /** 웹훅 서명 검증. 서명 자리에 "valid" 가 오면 통과 */
    override fun verifyWebhook(headers: Map<String, String>, rawBody: String): String? {
        if (headers["webhook-signature"] != "valid") return null

        return headers["webhook-id"]
    }

    /** 승인이나 취소가 기간 안에 있는 결제 조회. 토스 거래 조회처럼 거래 시각 기준 */
    override fun findPayments(from: Instant, to: Instant): List<GatewayPayment> =
        payments.values.filter { within(it.approvedAt, from, to) || within(canceledAt[it.orderNo], from, to) }

    private fun within(at: Instant?, from: Instant, to: Instant) = at != null && at >= from && at < to

    /** 저장한 결제와 스위치를 비운다 */
    fun reset() {
        registered.clear()
        payments.clear()
        canceledAt.clear()
        byKey.clear()
        nextResult = Outcome.SUCCESS
        amountOverride = null
        cancelFailCount = 0
        preRegisterFails = false
        held.getAndSet(null)?.release()
        confirmCalls.set(0)
    }

    /** 대행사 쪽에만 결제 생성. 기록 대조 테스트용 */
    fun plant(orderNo: String, amount: Long, at: Instant) {
        payments[orderNo] = paid(orderNo, amount, at)
    }

    /** PAID 상태의 GatewayPayment 생성 */
    private fun paid(orderNo: String, amount: Long, at: Instant) = GatewayPayment(
        orderNo = orderNo,
        transactionId = "tx-${UUID.randomUUID()}",
        amount = amount,
        method = "CARD",
        status = GatewayStatus.PAID,
        approvedAt = at,
    )

    /** 붙잡힌 승인 하나 */
    class Hold {
        private val entered = CountDownLatch(1)
        private val released = CountDownLatch(1)

        fun awaitEntered() {
            check(entered.await(5, TimeUnit.SECONDS)) { "승인이 들어오지 않았습니다" }
        }

        fun release() = released.countDown()

        internal fun pass() {
            entered.countDown()
            released.await(5, TimeUnit.SECONDS)
        }
    }
}
