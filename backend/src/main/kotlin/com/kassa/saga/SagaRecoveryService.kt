package com.kassa.saga

import com.kassa.common.error.BusinessException
import com.kassa.common.error.ErrorCode
import com.kassa.order.repository.OrderRepository
import com.kassa.saga.domain.SagaInstance
import com.kassa.saga.domain.SagaStatus
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.util.UUID
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Service

private val log = LoggerFactory.getLogger(SagaRecoveryService::class.java)

// 요청이 끊겨 멈춘 사가를 이어서 끝낸다
@Service
class SagaRecoveryService(
    private val recorder: SagaRecorder,
    private val orderRepository: OrderRepository,
    private val orchestrator: OrderSagaOrchestrator,
    private val clock: Clock,
) {

    // 멈춘 사가를 가져와 다시 돌린다. 리턴은 가져온 건수
    // 결제 기록 없이 멈춘 사가는 승인을 새로 걸지 않고 대행사에 승인이 없으면 주문을 닫는다
    fun recoverStuck(stuckAfter: Duration): Int {
        val cutoff = Instant.now(clock).minus(stuckAfter)
        // 보상 도중 멈춘 사가도 같이 가져와 남은 보상을 잇는다
        val stuck = recorder.claimStuck(SagaStatus.RUNNING, cutoff, RECOVER_BATCH) +
            recorder.claimStuck(SagaStatus.COMPENSATING, cutoff, RECOVER_BATCH)

        for (instance in stuck) {
            // 회원이 다시 시도한 횟수는 세지 않음
            if (instance.status == SagaStatus.RUNNING && instance.recoveryCount >= MAX_ATTEMPTS) {
                stop(instance)
                continue
            }

            val order = orderRepository.findByOrderNo(instance.orderNo) ?: continue
            try {
                orchestrator.start(instance.orderNo, order.userId, null, resumed = true)
            } catch (e: Exception) {
                // 남은 보상을 마치고 닫힌 사가는 실패가 아니다
                val closed = e is BusinessException && e.errorCode == ErrorCode.PAYMENT_CLOSED
                if (!closed) log.warn("사가 복구 실패: {}", instance.orderNo, e)
            }
        }
        return stuck.size
    }

    // 재시도 상한에 닿은 사가 멈춤. 다른 실행이 임대 중이면 건너뜀
    private fun stop(instance: SagaInstance) {
        val leaseToken = UUID.randomUUID().toString()
        val held = recorder.acquire(instance, leaseToken) ?: return

        try {
            if (held.status != SagaStatus.RUNNING) {
                return
            }

            recorder.giveUp(held)
            log.error("사가 재시도 상한: {} {}", held.orderNo, held.currentStep)
        } finally {
            recorder.release(held, leaseToken)
        }
    }

    companion object {
        const val RECOVER_BATCH = 20

        // 복구가 이 횟수째 집으면 멈춤. 5분마다라 약 20분
        const val MAX_ATTEMPTS = 5
    }
}
