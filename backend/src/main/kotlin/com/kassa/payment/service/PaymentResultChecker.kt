package com.kassa.payment.service

import com.kassa.order.domain.OrderStatus
import com.kassa.payment.domain.Payment
import com.kassa.payment.domain.PaymentStatus
import com.kassa.payment.gateway.GatewayStatus
import com.kassa.payment.gateway.PaymentGateway
import com.kassa.payment.repository.PaymentRepository
import com.kassa.order.repository.OrderRepository
import java.time.Clock
import java.time.Duration
import java.time.Instant
import org.slf4j.LoggerFactory
import org.springframework.data.domain.Limit
import org.springframework.stereotype.Service

private val log = LoggerFactory.getLogger(PaymentResultChecker::class.java)

// 타임아웃으로 결과를 모르는 결제를 대행사에 물어 확정한다
// 주문 상태는 건드리지 않는다. 그 뒤는 사가 복구가 맡는다
// 닫힌 주문에 승인된 결제가 남으면 취소하고, 끝나지 않은 결제 취소는 다시 걸어 마무리한다
@Service
class PaymentResultChecker(
    private val recorder: PaymentResultRecorder,
    private val paymentRepository: PaymentRepository,
    private val orderRepository: OrderRepository,
    private val cancelOrderService: CancelOrderService,
    private val gateway: PaymentGateway,
    private val clock: Clock,
) {

    // 결과를 모르는 결제를 한 번에 CHECK_BATCH 건까지 확정. 리턴은 확정한 건수
    fun checkStale(staleAfter: Duration): Int {
        val cutoff = Instant.now(clock).minus(staleAfter)
        val stale = recorder.claimStale(cutoff, CHECK_BATCH)
        var settled = 0

        for (payment in stale) {
            if (checkOne(payment)) {
                settled++
            }
        }

        return settled
    }

    private fun checkOne(payment: Payment): Boolean {
        val order = orderRepository.findById(payment.orderId).orElse(null)
        if (order == null) {
            log.warn("결제에 딸린 주문 없음: {}", payment.id)
            return false
        }

        val result = runCatching { gateway.getPayment(order.orderNo) }.getOrElse {
            log.warn("결제 결과 조회 실패: {}", order.orderNo, it)
            return false
        }

        if (result == null || result.status != GatewayStatus.PAID) {
            recorder.fail(payment, "대행사에 승인 기록 없음")
            return true
        }

        recorder.approve(payment, result)
        return true
    }

    // 닫힌 주문에 승인된 채 남은 결제를 대행사에서 취소. 리턴은 취소한 건수
    fun refundClosed(): Int {
        val closed = listOf(OrderStatus.FAILED, OrderStatus.CANCELED)
        val left = paymentRepository
            .findAllByStatusAndOrderStatusInOrderByIdAsc(PaymentStatus.PAID, closed, Limit.of(CHECK_BATCH))
        var refunded = 0

        for (payment in left) {
            val orderNo = payment.order!!.orderNo
            try {
                cancelOrderService.refund(payment.orderId, orderNo)
                refunded++
            } catch (e: Exception) {
                log.warn("닫힌 주문의 결제 취소 실패: {}", orderNo, e)
            }
        }

        return refunded
    }

    // 오래 끝나지 않은 결제 취소를 같은 키로 다시 요청하고 주문을 취소로 닫음. 리턴은 마무리한 건수
    fun finishCancels(staleAfter: Duration): Int {
        val cutoff = Instant.now(clock).minus(staleAfter)
        val left = paymentRepository.findAllByStatusInAndOrderStatusAndCancelRequestedAtBeforeOrderByIdAsc(
            listOf(PaymentStatus.PAID, PaymentStatus.CANCELED),
            OrderStatus.PAID,
            cutoff,
            Limit.of(CHECK_BATCH),
        )
        var finished = 0

        for (payment in left) {
            val order = payment.order!!
            try {
                cancelOrderService.cancel(order.userId, order.orderNo)
                finished++
            } catch (e: Exception) {
                log.warn("끝나지 않은 결제 취소 재시도 실패: {}", order.orderNo, e)
            }
        }

        return finished
    }

    companion object {
        const val CHECK_BATCH = 20
    }
}
