package com.kassa.saga.step

import com.kassa.common.error.BusinessException
import com.kassa.common.error.ErrorCode
import com.kassa.order.domain.Order
import com.kassa.order.domain.OrderStatus
import com.kassa.order.repository.OrderRepository
import com.kassa.payment.domain.Payment
import com.kassa.payment.domain.PaymentStatus
import com.kassa.payment.gateway.AlreadyPaidException
import com.kassa.payment.gateway.GatewayException
import com.kassa.payment.gateway.GatewayPayment
import com.kassa.payment.gateway.GatewayStatus
import com.kassa.payment.gateway.GatewayTimeoutException
import com.kassa.payment.gateway.PaymentGateway
import com.kassa.payment.repository.PaymentRepository
import com.kassa.saga.SagaContext
import com.kassa.saga.SagaStepHandler
import java.time.Instant
import java.time.Clock
import java.util.UUID
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Component

private val log = LoggerFactory.getLogger(ApprovePaymentStep::class.java)

// 대행사 승인과 취소
@Component
class ApprovePaymentStep(
    private val orderRepository: OrderRepository,
    private val paymentRepository: PaymentRepository,
    private val gateway: PaymentGateway,
    private val clock: Clock,
) : SagaStepHandler {

    override val name = NAME

    // 승인 결과를 Payment 에 저장
    // 트랜잭션을 걸지 않는다. 대행사 응답을 기다리는 동안 DB 커넥션을 쥐게 된다
    override fun execute(context: SagaContext): String? {
        val now = Instant.now(clock)

        val order = orderRepository.findByOrderNoAndUserId(context.orderNo, context.userId)
            ?: throw BusinessException(ErrorCode.ORDER_NOT_FOUND)

        // 확인 스케줄러가 PAID 로 확정해 둔 결제가 있으면 그걸 쓴다
        // 새로 만들면 한 주문에 PAID 가 둘이 되어 부분 유니크 인덱스에 걸린다
        val settled = paymentRepository.findByOrderIdAndStatus(order.id!!, PaymentStatus.PAID)
        if (settled != null) {
            checkAmount(settled, order)
            return settled.id.toString()
        }

        // 취소 · 만료로 닫힌 주문에는 승인을 걸지 않음
        if (order.status == OrderStatus.CANCELED || order.status == OrderStatus.FAILED) {
            throw BusinessException(ErrorCode.ORDER_NOT_PAYABLE)
        }

        // 재시도면 앞서 만든 행을 다시 쓴다. 매번 만들면 REQUESTED 가 쌓인다
        val pending = paymentRepository.findByOrderIdAndStatus(order.id!!, PaymentStatus.REQUESTED)

        // 결제창 토큰 없이 다시 돌면 승인을 다시 걸 수 없어 대행사에 결과 조회
        if (pending != null && context.approvalToken == null) {
            return settle(pending, order, now)
        }

        // 회원 요청 없이 이어서 도는 실행은 승인을 새로 걸지 않음
        if (context.resumed) {
            return adopt(order, now)
        }

        val payment = pending ?: paymentRepository.save(Payment(order.id!!, order.totalAmount))

        // 이미 승인된 건은 성공으로 친다. 실패로 보면 멀쩡한 결제를 보상으로 취소한다
        // 타임아웃은 잡지 않는다. REQUESTED 로 남아야 확인 스케줄러가 가져간다
        val result: GatewayPayment = try {
            gateway.confirmPayment(
                context.orderNo,
                order.totalAmount,
                context.idempotencyKey(),
                context.approvalToken,
            )
        } catch (e: AlreadyPaidException) {
            e.payment
        } catch (e: GatewayException) {
            payment.fail(e.message ?: "승인 거절")
            paymentRepository.save(payment)
            throw e
        }

        // 입금 대기처럼 승인으로 끝나지 않은 응답은 거절로 처리
        if (result.status != GatewayStatus.PAID) {
            payment.fail("승인되지 않은 상태: ${result.status}")
            paymentRepository.save(payment)
            throw GatewayException("승인되지 않은 결제입니다", result.status.name)
        }

        payment.approve(result.transactionId, result.method, result.amount, result.approvedAt ?: now)
        paymentRepository.save(payment)

        // 사전 등록으로 한 번 막았지만 응답으로 다시 확인한다
        checkAmount(payment, order)
        return payment.id.toString()
    }

    // 결과를 모르는 승인을 대행사 조회로 확정. 승인 기록이 없으면 결과 확인 스케줄러를 기다림
    private fun settle(payment: Payment, order: Order, now: Instant): String {
        val result = gateway.getPayment(order.orderNo)
        if (result == null || result.status != GatewayStatus.PAID) {
            throw GatewayTimeoutException("승인 결과를 아직 모릅니다")
        }

        payment.approve(result.transactionId, result.method, result.amount, result.approvedAt ?: now)
        paymentRepository.save(payment)

        checkAmount(payment, order)
        return payment.id.toString()
    }

    // 대행사에 승인이 있으면 그 결제를 받아 적고, 없으면 결제할 수 없는 주문으로 실패
    private fun adopt(order: Order, now: Instant): String {
        val result = gateway.getPayment(order.orderNo)
        if (result == null || result.status != GatewayStatus.PAID) {
            throw BusinessException(ErrorCode.ORDER_NOT_PAYABLE)
        }

        val payment = Payment(order.id!!, order.totalAmount)
        payment.approve(result.transactionId, result.method, result.amount, result.approvedAt ?: now)
        paymentRepository.save(payment)

        checkAmount(payment, order)
        return payment.id.toString()
    }

    // 승인 금액이 주문 금액과 다르면 실패. 승인된 결제는 보상이 취소
    private fun checkAmount(payment: Payment, order: Order) {
        if (payment.amount != order.totalAmount) {
            log.warn("승인 금액 불일치: {} {} != {}", order.orderNo, order.totalAmount, payment.amount)
            throw BusinessException(ErrorCode.PAYMENT_AMOUNT_MISMATCH)
        }
    }

    // 승인된 결제가 있으면 대행사 취소를 부르고 Payment 를 CANCELED 로
    override fun compensate(context: SagaContext) {
        val now = Instant.now(clock)

        val order = orderRepository.findByOrderNoAndUserId(context.orderNo, context.userId) ?: return
        val payment = paymentRepository.findByOrderIdAndStatus(order.id!!, PaymentStatus.PAID) ?: return

        // 호출 전에 저장해야 재시도에 같은 키를 보낸다
        val cancelKey = payment.startCancel(UUID.randomUUID().toString(), now)
        paymentRepository.save(payment)

        gateway.cancelPayment(context.orderNo, payment.amount, cancelKey)

        payment.cancel(now)
        paymentRepository.save(payment)
    }

    companion object {
        const val NAME = "APPROVE_PAYMENT"
    }
}
