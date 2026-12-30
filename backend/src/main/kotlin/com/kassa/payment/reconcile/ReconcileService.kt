package com.kassa.payment.reconcile

import com.kassa.order.repository.OrderRepository
import com.kassa.payment.domain.Payment
import com.kassa.payment.domain.PaymentStatus
import com.kassa.payment.gateway.GatewayPayment
import com.kassa.payment.gateway.GatewayStatus
import com.kassa.payment.gateway.PaymentGateway
import com.kassa.payment.repository.PaymentRepository
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZonedDateTime
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional

private val log = LoggerFactory.getLogger(ReconcileService::class.java)

// 대행사에 남은 결제와 내 DB 의 결제를 하루치씩 대조한다
// 회계에서 두 장부를 맞춰 보는 작업을 reconciliation 이라 불러서 이름을 그렇게 뒀다
// 승인 응답·웹훅·확인 스케줄러가 모두 놓친 건이 여기서 드러난다
@Service
class ReconcileService(
    private val gateway: PaymentGateway,
    private val paymentRepository: PaymentRepository,
    private val orderRepository: OrderRepository,
    private val diffRepository: ReconcileDiffRepository,
    private val runRepository: ReconcileRunRepository,
    private val clock: Clock,
) {

    // 대조할 때가 지났는데 돌리지 않은 날짜를 오래된 날부터 대조. 리턴은 대조한 날짜 수
    fun reconcileMissed(): Int {
        val now = ZonedDateTime.ofInstant(Instant.now(clock), KST)
        val latest = now.toLocalDate().minusDays(if (now.toLocalTime() >= READY_AT) 1 else 2)

        var ran = 0
        for (back in LOOKBACK_DAYS - 1 downTo 0) {
            val targetDate = latest.minusDays(back.toLong())
            if (runRepository.existsById(targetDate)) continue

            val found = reconcile(targetDate)
            runRepository.save(ReconcileRun(targetDate, found, Instant.now(clock)))
            if (found > 0) log.warn("결제 기록 불일치 {}건: {}", found, targetDate)
            ran++
        }

        return ran
    }

    // 리턴은 불일치 건수
    // 자동으로 고치지 않는다. 돈이 걸린 자리를 배치가 임의로 맞추면 틀렸을 때 되돌릴 근거가 없다
    fun reconcile(targetDate: LocalDate): Int {
        val from = targetDate.atStartOfDay(KST).toInstant()
        val to = targetDate.plusDays(1).atStartOfDay(KST).toInstant()

        val gatewayPayments = gateway.findPayments(from, to).associateBy { it.orderNo }
        // 그날 승인된 내 결제를 주문번호로 묶는다. 승인 뒤 취소된 결제도 대행사 목록에 있어 같이 본다
        // 결제마다 주문을 읽으면 결제 수만큼 조회가 나간다. 한 번에 읽어 맞춘다
        val approved = listOf(PaymentStatus.PAID, PaymentStatus.CANCELED)
        val payments = paymentRepository.findAllByStatusInAndApprovedAtBetween(approved, from, to)
        val orderNos = orderRepository.findAllById(payments.map { it.orderId })
            .associate { it.id!! to it.orderNo }
        val local = payments
            .mapNotNull { payment -> orderNos[payment.orderId]?.let { it to payment } }
            .toMap()

        var found = 0

        for (orderNo in gatewayPayments.keys - local.keys) {
            val side = describe(gatewayPayments.getValue(orderNo))
            if (record(targetDate, orderNo, DiffKind.MISSING_LOCAL, side, null)) found++
        }

        for (orderNo in local.keys - gatewayPayments.keys) {
            val side = describe(local.getValue(orderNo))
            if (record(targetDate, orderNo, DiffKind.MISSING_GATEWAY, null, side)) found++
        }

        for (orderNo in gatewayPayments.keys intersect local.keys) {
            val remote = gatewayPayments.getValue(orderNo)
            val mine = local.getValue(orderNo)
            if (remote.amount != mine.amount) {
                if (record(targetDate, orderNo, DiffKind.AMOUNT_MISMATCH, describe(remote), describe(mine))) found++
                continue
            }
            if (sameStatus(remote.status, mine.status)) continue

            // 목록은 그 기간 마지막 거래의 상태라 지금 상태로 다시 확인
            val current = gateway.getPayment(orderNo) ?: remote
            if (sameStatus(current.status, mine.status)) continue

            if (record(targetDate, orderNo, DiffKind.STATUS_MISMATCH, describe(current), describe(mine))) found++
        }

        return found
    }

    private fun sameStatus(remote: GatewayStatus, local: PaymentStatus) = when (local) {
        PaymentStatus.PAID -> remote == GatewayStatus.PAID
        PaymentStatus.CANCELED -> remote == GatewayStatus.CANCELED
        else -> false
    }

    private fun describe(payment: GatewayPayment) =
        "amount=${payment.amount}, status=${payment.status}, tx=${payment.transactionId}"

    private fun describe(payment: Payment) =
        "amount=${payment.amount}, status=${payment.status}, tx=${payment.transactionId}"

    // 같은 날짜·주문번호·종류가 이미 있으면 넣지 않는다. 리턴은 새로 넣었는지
    @Transactional
    fun record(
        targetDate: LocalDate,
        orderNo: String?,
        kind: DiffKind,
        gatewaySide: String?,
        localSide: String?,
    ): Boolean {
        if (diffRepository.existsByTargetDateAndOrderNoAndKind(targetDate, orderNo, kind)) {
            return false
        }

        // 돈만 받고 주문이 없는 상태다. 사람이 바로 볼 자리다
        if (kind == DiffKind.MISSING_LOCAL) {
            log.error("대행사에만 있는 결제: {} {}", targetDate, orderNo)
        }

        diffRepository.save(ReconcileDiff(targetDate, orderNo, kind, gatewaySide, localSide))
        return true
    }

    companion object {
        val KST: ZoneId = ZoneId.of("Asia/Seoul")

        // 전날 대조를 시작하는 서울 시각. 웹훅 재전송이 5.7시간까지 이어져 그 전에는 오는 중인 웹훅을 불일치로 잡음
        val READY_AT: LocalTime = LocalTime.of(4, 30)

        // 놓친 날짜를 찾는 범위
        const val LOOKBACK_DAYS = 7
    }
}
