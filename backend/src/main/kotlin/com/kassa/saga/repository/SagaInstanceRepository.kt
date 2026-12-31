package com.kassa.saga.repository

import com.kassa.saga.domain.SagaInstance
import com.kassa.saga.domain.SagaStatus
import jakarta.persistence.LockModeType
import jakarta.persistence.QueryHint
import java.time.Instant
import org.springframework.data.domain.Limit
import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.Lock
import org.springframework.data.jpa.repository.Query
import org.springframework.data.jpa.repository.QueryHints
import org.springframework.data.repository.query.Param

interface SagaInstanceRepository : JpaRepository<SagaInstance, Long> {

    fun findByOrderNo(orderNo: String): SagaInstance?

    // 잠그지 않는 상태별 조회
    fun findAllByStatus(status: SagaStatus): List<SagaInstance>

    // 그 상태가 아닌 사가가 주문에 있는지
    fun existsByOrderNoAndStatusNot(orderNo: String, status: SagaStatus): Boolean

    // 멈춘 사가. 다른 워커가 잡은 행은 건너뛴다
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @QueryHints(QueryHint(name = "jakarta.persistence.lock.timeout", value = "-2"))
    @Query("select s from SagaInstance s where s.status = :status and s.updatedAt < :cutoff order by s.id")
    fun findStuck(
        @Param("status") status: SagaStatus,
        @Param("cutoff") cutoff: Instant,
        limit: Limit,
    ): List<SagaInstance>
}
