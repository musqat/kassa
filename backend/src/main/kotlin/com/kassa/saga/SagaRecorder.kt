package com.kassa.saga

import com.kassa.saga.domain.SagaInstance
import com.kassa.saga.domain.SagaStatus
import com.kassa.saga.domain.SagaStep
import com.kassa.saga.repository.SagaInstanceRepository
import com.kassa.saga.repository.SagaLeaseRepository
import com.kassa.saga.repository.SagaStepRepository
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.util.UUID
import org.springframework.dao.DataIntegrityViolationException
import org.springframework.data.domain.Limit
import org.springframework.stereotype.Component
import org.springframework.transaction.annotation.Propagation
import org.springframework.transaction.annotation.Transactional

// 사가 진행 상황 저장
// 메서드마다 자기 트랜잭션으로 커밋한다. 바깥이 나중에 실패해도 저장한 것은 남는다
@Component
class SagaRecorder(
    private val instanceRepository: SagaInstanceRepository,
    private val stepRepository: SagaStepRepository,
    private val leaseRepository: SagaLeaseRepository,
    private val clock: Clock,
) {

    // 사가 확보. 주문번호당 하나. 동시에 만들면 유니크 제약에 걸린 쪽이 먼저 만든 행을 읽음
    // 트랜잭션 밖에서 실행. 저장이 실패해도 다시 읽을 수 있음
    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    fun startOrFind(orderNo: String): SagaInstance {
        instanceRepository.findByOrderNo(orderNo)?.let { return it }

        val instance = SagaInstance(SAGA_TYPE, orderNo).apply { touch(Instant.now(clock)) }
        return try {
            instanceRepository.save(instance)
        } catch (e: DataIntegrityViolationException) {
            instanceRepository.findByOrderNo(orderNo) ?: throw e
        }
    }

    // 실행 임대 확보. 잡으면 최신 상태로 다시 읽은 사가, 다른 실행이 잡고 있으면 null
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    fun acquire(instance: SagaInstance, token: String): SagaInstance? {
        val now = Instant.now(clock)
        val lease = leaseRepository.findWithLockById(instance.id!!)
        if (lease == null || !lease.take(token, now, now.plus(LEASE))) {
            return null
        }

        return instanceRepository.findById(instance.id!!).get()
    }

    // 실행 임대 확인과 연장. 다른 실행이 가져갔으면 SagaBusyException
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    fun keepLease(instance: SagaInstance, token: String) {
        val lease = leaseRepository.findWithLockById(instance.id!!)
        if (lease == null || !lease.renew(token, Instant.now(clock).plus(LEASE))) {
            throw SagaBusyException(instance.orderNo)
        }
    }

    // 실행 임대 반납
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    fun release(instance: SagaInstance, token: String) {
        leaseRepository.findWithLockById(instance.id!!)?.release(token)
    }

    // SagaStep 실행 직전에 시도 횟수와 멱등키 저장
    // 같은 이름으로 다시 시작해도 행은 하나다. 멱등키는 처음 값을 지킨다
    // 대행사를 부른 뒤에 저장하면 그 사이에 죽었을 때 키를 잃는다
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    fun beginStep(instance: SagaInstance, stepName: String): SagaStep {
        val now = Instant.now(clock)
        val step = stepRepository.findBySagaInstanceIdAndStepName(instance.id!!, stepName)
            ?: SagaStep(instance.id!!, stepName)

        step.begin(now)
        step.claimKey(UUID.randomUUID().toString())
        instance.enterStep(stepName, now)

        instanceRepository.save(instance)
        return stepRepository.save(step)
    }

    // SagaStep 성공 저장
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    fun stepDone(step: SagaStep, payload: String?) {
        step.done(payload)
        stepRepository.save(step)
    }

    // SagaStep 실패 저장. 사유 포함
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    fun stepFailed(step: SagaStep, reason: String) {
        step.fail(reason)
        stepRepository.save(step)
    }

    // 사가 완료 저장
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    fun complete(instance: SagaInstance) {
        instance.complete(Instant.now(clock))
        instanceRepository.save(instance)
    }

    // 보상 시작 저장
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    fun startCompensating(instance: SagaInstance) {
        instance.startCompensating(Instant.now(clock))
        instanceRepository.save(instance)
    }

    // SagaStep 보상 완료 저장
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    fun stepCompensated(step: SagaStep) {
        step.compensated()
        stepRepository.save(step)
    }

    // 보상까지 끝난 사가 저장
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    fun compensated(instance: SagaInstance) {
        instance.compensated(Instant.now(clock))
        instanceRepository.save(instance)
    }

    // 재시도 상한 저장
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    fun giveUp(instance: SagaInstance) {
        instance.giveUp(Instant.now(clock))
        instanceRepository.save(instance)
    }

    // 관리자가 정리한 사가 저장
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    fun abandon(instance: SagaInstance) {
        instance.abandon(Instant.now(clock))
        instanceRepository.save(instance)
    }

    // 보상이 거듭 실패해 멈춘 사가 저장
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    fun needsAttention(instance: SagaInstance) {
        instance.needsAttention(Instant.now(clock))
        instanceRepository.save(instance)
    }

    // 멈춘 사가 조회. 잠근 채로 집은 횟수를 세고 갱신 시각을 밀어 다음 주기에 다시 걸리지 않게 한다
    // 짧은 트랜잭션이다. 대행사 호출은 이 밖에서 한다
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    fun claimStuck(status: SagaStatus, cutoff: Instant, limit: Int): List<SagaInstance> {
        val now = Instant.now(clock)
        val stuck = instanceRepository.findStuck(status, cutoff, Limit.of(limit))

        stuck.forEach { it.claimForRecovery(now) }
        return instanceRepository.saveAll(stuck)
    }

    // 지나온 SagaStep 을 실행 순서대로 조회. 보상은 역순으로 처리
    @Transactional(readOnly = true)
    fun stepsOf(instanceId: Long): List<SagaStep> =
        stepRepository.findAllBySagaInstanceIdOrderByIdAsc(instanceId)

    companion object {
        const val SAGA_TYPE = "ORDER_PAYMENT"

        // 실행 임대 기한. 단계에 들어갈 때마다 이만큼 연장. 한 단계의 대행사 호출 제한 시간 합보다 긴 값
        val LEASE: Duration = Duration.ofMinutes(2)
    }
}
