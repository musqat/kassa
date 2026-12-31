package com.kassa.saga.repository

import com.kassa.saga.domain.SagaInstance
import com.kassa.saga.domain.SagaStatus
import jakarta.persistence.LockModeType
import jakarta.persistence.QueryHint
import java.time.Instant
import org.springframework.data.domain.Limit
import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.Lock
import org.springframework.data.jpa.repository.Modifying
import org.springframework.data.jpa.repository.Query
import org.springframework.data.jpa.repository.QueryHints
import org.springframework.data.repository.query.Param

interface SagaInstanceRepository : JpaRepository<SagaInstance, Long> {

    fun findByOrderNo(orderNo: String): SagaInstance?

    // 잠그지 않는 상태별 조회
    fun findAllByStatus(status: SagaStatus): List<SagaInstance>

    // 그 상태가 아닌 사가가 주문에 있는지
    fun existsByOrderNoAndStatusNot(orderNo: String, status: SagaStatus): Boolean

    // 없을 때만 생성. 같은 주문번호가 동시에 와도 행은 하나
    @Modifying
    @Query(
        nativeQuery = true,
        value = """
            insert into saga_instance (saga_type, order_no, status, updated_at)
            values (:sagaType, :orderNo, 'RUNNING', :now)
            on conflict (order_no) do nothing
        """,
    )
    fun insertIfAbsent(
        @Param("sagaType") sagaType: String,
        @Param("orderNo") orderNo: String,
        @Param("now") now: Instant,
    ): Int

    // 실행 임대 확보. 비어 있거나 기한이 지난 임대만 잡음
    @Modifying
    @Query(
        nativeQuery = true,
        value = """
            update saga_instance set lease_token = :token, lease_until = :until
            where id = :id and (lease_until is null or lease_until < :now)
        """,
    )
    fun acquireLease(
        @Param("id") id: Long,
        @Param("token") token: String,
        @Param("until") until: Instant,
        @Param("now") now: Instant,
    ): Int

    // 실행 임대 반납. 토큰이 같은 임대만
    @Modifying
    @Query(
        nativeQuery = true,
        value = "update saga_instance set lease_token = null, lease_until = null where id = :id and lease_token = :token",
    )
    fun releaseLease(@Param("id") id: Long, @Param("token") token: String): Int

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
