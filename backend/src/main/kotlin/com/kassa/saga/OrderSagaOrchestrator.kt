package com.kassa.saga

import com.kassa.common.error.BusinessException
import com.kassa.common.error.ErrorCode
import com.kassa.order.repository.OrderRepository
import com.kassa.order.service.OrderService
import com.kassa.payment.gateway.GatewayTimeoutException
import com.kassa.saga.domain.SagaInstance
import com.kassa.saga.domain.SagaStatus
import com.kassa.saga.domain.StepStatus
import com.kassa.saga.domain.SagaStep
import com.kassa.saga.step.ApprovePaymentStep
import com.kassa.saga.step.ConfirmOrderStep
import java.util.UUID
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Component

private val log = LoggerFactory.getLogger(OrderSagaOrchestrator::class.java)

// SagaStep 을 순서대로 실행하고 결과를 SagaRecorder 에 남긴다
@Component
class OrderSagaOrchestrator(
    private val recorder: SagaRecorder,
    private val orderService: OrderService,
    private val orderRepository: OrderRepository,
    approvePayment: ApprovePaymentStep,
    confirmOrder: ConfirmOrderStep,
) {

    // 실행 순서. 스프링이 주입하는 목록은 순서를 보장하지 않아 직접 세운다
    private val steps: List<SagaStepHandler> = listOf(approvePayment, confirmOrder)

    // 승인부터 주문 확정까지. resumed 는 회원 요청 없이 멈춘 사가를 이어서 실행하는 경우
    fun start(orderNo: String, userId: Long, approvalToken: String?, resumed: Boolean = false) {
        // 남의 주문번호로 사가가 생기지 않게 주인부터 본다
        orderRepository.findByOrderNoAndUserId(orderNo, userId)
            ?: throw BusinessException(ErrorCode.ORDER_NOT_FOUND)

        // 같은 주문의 사가는 임대를 잡은 실행 하나만 진행
        val leaseToken = UUID.randomUUID().toString()
        val instance = recorder.acquire(recorder.startOrFind(orderNo), leaseToken)
            ?: throw SagaBusyException(orderNo)

        try {
            run(orderNo, userId, approvalToken, resumed, instance, leaseToken)
        } finally {
            recorder.release(instance, leaseToken)
        }
    }

    private fun run(
        orderNo: String,
        userId: Long,
        approvalToken: String?,
        resumed: Boolean,
        instance: SagaInstance,
        leaseToken: String,
    ) {
        // 끝난 사가는 다시 돌지 않는다. SagaStep 을 또 실행하면 결제가 두 건 된다
        if (instance.status == SagaStatus.COMPLETED) {
            return
        }

        // 보상 도중 멈춘 사가는 남은 보상부터 마침
        if (instance.status == SagaStatus.COMPENSATING) {
            compensate(orderNo, userId, approvalToken, resumed, instance, leaseToken)
        }

        if (instance.status == SagaStatus.FAILED || instance.status == SagaStatus.NEEDS_ATTENTION){
            throw BusinessException(ErrorCode.PAYMENT_CLOSED)
        }

        for (handler in steps) {
            // 기한이 지나 임대를 잃었으면 다음 단계로 가지 않음
            recorder.keepLease(instance, leaseToken)
            val step = recorder.beginStep(instance, handler.name)
            val context = contextFor(orderNo, userId, approvalToken, resumed, instance, step)

            try {
                val payload = handler.execute(context)
                recorder.stepDone(step, payload)
            } catch (e: Exception) {
                recorder.stepFailed(step, e.message ?: e.javaClass.simpleName)
                log.warn("사가 단계 실패: {} {}", orderNo, handler.name, e)

                // 타임아웃은 결과를 모르니 되돌리지 않는다. 확인 스케줄러가 정한 뒤 복구가 잇는다
                if (e is GatewayTimeoutException) throw e

                compensate(orderNo, userId, approvalToken, resumed, instance, leaseToken)

                throw e
            }
        }

        recorder.complete(instance)
    }

    // 실패한 SagaStep 과 마친 SagaStep 을 역순으로 되돌린다(보상). 실패한 단계도 대행사에 남긴 것이 있으면 되돌림
    // 다 되돌리면 주문을 닫는다. 하나라도 못 되돌리면 뒤는 손대지 않고 NEEDS_ATTENTION 으로 멈춘다
    // 보상 실패는 밖으로 던지지 않는다. 부른 쪽이 원래 예외를 던진다
    private fun compensate(
        orderNo: String,
        userId: Long,
        approvalToken: String?,
        resumed: Boolean,
        instance: SagaInstance,
        leaseToken: String,
    ) {
        // 임대를 잃은 실행은 되돌리기를 시작하지 않음
        recorder.keepLease(instance, leaseToken)
        if (instance.status == SagaStatus.RUNNING) {
            recorder.startCompensating(instance)
        }

        val targets = recorder.stepsOf(instance.id!!)
            .filter { it.status == StepStatus.DONE || it.status == StepStatus.FAILED }
        for (step in targets.reversed()) {
            val handler = steps.first { it.name == step.stepName }
            val context = contextFor(orderNo, userId, approvalToken, resumed, instance, step)
            try {
                handler.compensate(context)
                if (step.status == StepStatus.DONE) {
                    recorder.stepCompensated(step)
                }
            } catch (e: Exception) {
                log.warn("보상 실패: {} {}", orderNo, step.stepName, e)
                recorder.needsAttention(instance)
                return
            }
        }
        recorder.compensated(instance)
        orderService.closeFailed(orderNo)
    }

    // SagaStep 이 멱등키와 앞선 payload 를 읽는 통로
    private fun contextFor(
        orderNo: String,
        userId: Long,
        approvalToken: String?,
        resumed: Boolean,
        instance: SagaInstance,
        step: SagaStep,
    ) = SagaContext(
        orderNo = orderNo,
        userId = userId,
        approvalToken = approvalToken,
        resumed = resumed,
        // beginStep 에서 잡아 저장한 키다. 없을 수 없다
        idempotencyKey = { step.idempotencyKey!! },
        payloadOf = { name ->
            recorder.stepsOf(instance.id!!)
                .firstOrNull { it.stepName == name }
                ?.payload
        },
    )
}

/** 같은 주문의 사가를 다른 실행이 처리 중 */
class SagaBusyException(orderNo: String) : RuntimeException("다른 실행이 처리 중인 사가입니다: $orderNo")
