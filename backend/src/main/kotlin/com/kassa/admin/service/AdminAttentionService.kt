package com.kassa.admin.service

import com.kassa.admin.dto.AdminAttentionResponse
import com.kassa.admin.dto.AttentionReason
import com.kassa.common.error.BusinessException
import com.kassa.common.error.ErrorCode
import com.kassa.order.domain.OrderStatus
import com.kassa.order.repository.OrderRepository
import com.kassa.order.service.OrderService
import com.kassa.payment.domain.Payment
import com.kassa.payment.domain.PaymentStatus
import com.kassa.payment.gateway.GatewayStatus
import com.kassa.payment.gateway.PaymentGateway
import com.kassa.payment.repository.PaymentRepository
import com.kassa.payment.service.CancelOrderService
import com.kassa.payment.service.PaymentResultRecorder
import com.kassa.saga.SagaRecorder
import com.kassa.saga.domain.SagaInstance
import com.kassa.saga.domain.SagaStatus
import com.kassa.saga.repository.SagaInstanceRepository
import java.time.Clock
import java.time.Duration
import java.util.UUID
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional

// 스케줄러가 끝내지 못해 사람이 봐야 하는 주문 목록과 정리
@Service
class AdminAttentionService(
    private val paymentRepository: PaymentRepository,
    private val instanceRepository: SagaInstanceRepository,
    private val orderRepository: OrderRepository,
    private val orderService: OrderService,
    private val sagaRecorder: SagaRecorder,
    private val resultRecorder: PaymentResultRecorder,
    private val cancelOrderService: CancelOrderService,
    private val gateway: PaymentGateway,
    private val clock: Clock,
) {

    // 오래된 순
    @Transactional(readOnly = true)
    fun findAll(): List<AdminAttentionResponse> {
        val cutoff = clock.instant().minus(PAYMENT_UNKNOWN_AFTER)
        val payments = paymentRepository.findAllByStatusAndRequestedAtBefore(PaymentStatus.REQUESTED, cutoff)
        val orderNos = orderRepository.findAllById(payments.map { it.orderId }).associate { it.id!! to it.orderNo }

        val unknown = payments.mapNotNull { payment ->
            orderNos[payment.orderId]?.let { AdminAttentionResponse(it, AttentionReason.PAYMENT_UNKNOWN, payment.requestedAt) }
        }
        // 이미 닫힌 주문의 멈춘 사가는 제외
        val sagas = instanceRepository.findAllByStatus(SagaStatus.NEEDS_ATTENTION)
        val pending = orderRepository.findAllByOrderNoIn(sagas.map { it.orderNo })
            .filter { it.status == OrderStatus.PENDING }
            .map { it.orderNo }
            .toSet()
        val stopped = sagas.filter { it.orderNo in pending }
            .map { AdminAttentionResponse(it.orderNo, AttentionReason.SAGA_STOPPED, it.updatedAt) }

        return (unknown + stopped).sortedBy { it.since }
    }

    // 결제 전 주문 정리. 결과를 모르는 결제는 대행사에 물어 정하고, 승인된 결제는 취소한 뒤 주문을 닫음
    // 트랜잭션을 걸지 않는다. 대행사 응답을 기다리는 동안 DB 커넥션을 쥐게 된다
    fun close(orderNo: String) {
        val order = orderRepository.findByOrderNo(orderNo)
            ?: throw BusinessException(ErrorCode.ORDER_NOT_FOUND)
        val instance = instanceRepository.findByOrderNo(orderNo)
        if (order.status != OrderStatus.PENDING || instance == null || !needsAttention(order.id!!, instance)) {
            throw BusinessException(ErrorCode.ORDER_NOT_CANCELABLE)
        }

        val leaseToken = UUID.randomUUID().toString()
        val held = sagaRecorder.acquire(instance, leaseToken)
            ?: throw BusinessException(ErrorCode.PAYMENT_IN_PROGRESS)

        try {
            if (held.status != SagaStatus.RUNNING && held.status != SagaStatus.NEEDS_ATTENTION) {
                throw BusinessException(ErrorCode.ORDER_NOT_CANCELABLE)
            }

            paymentRepository.findByOrderIdAndStatus(order.id!!, PaymentStatus.REQUESTED)
                ?.let { settle(it, orderNo) }
            if (paymentRepository.findByOrderIdAndStatus(order.id!!, PaymentStatus.PAID) != null) {
                cancelOrderService.refund(order.id!!, orderNo)
            }

            orderService.closeFailed(orderNo)
            sagaRecorder.abandon(held)
        } finally {
            sagaRecorder.release(held, leaseToken)
        }
    }

    // 확인 필요 목록에 나오는 주문인지. 멈춘 사가이거나 결과를 모른 지 오래된 결제
    private fun needsAttention(orderId: Long, instance: SagaInstance): Boolean {
        if (instance.status == SagaStatus.NEEDS_ATTENTION) {
            return true
        }

        val unknown = paymentRepository.findByOrderIdAndStatus(orderId, PaymentStatus.REQUESTED)
        return unknown != null && unknown.requestedAt < clock.instant().minus(PAYMENT_UNKNOWN_AFTER)
    }

    // 결과를 모르는 결제를 대행사 조회로 확정
    private fun settle(payment: Payment, orderNo: String) {
        val result = gateway.getPayment(orderNo)
        if (result != null && result.status == GatewayStatus.PAID) {
            resultRecorder.approve(payment, result)
        } else {
            resultRecorder.fail(payment, "대행사에 승인 기록 없음")
        }
    }

    companion object {
        // 결과 확인 주기(1분)를 여러 번 넘긴 승인 요청
        val PAYMENT_UNKNOWN_AFTER: Duration = Duration.ofMinutes(10)
    }
}
