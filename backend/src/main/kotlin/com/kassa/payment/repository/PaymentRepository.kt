package com.kassa.payment.repository

import com.kassa.order.domain.OrderStatus
import com.kassa.payment.domain.Payment
import com.kassa.payment.domain.PaymentStatus
import jakarta.persistence.LockModeType
import jakarta.persistence.QueryHint
import java.time.Instant
import org.springframework.data.domain.Limit
import org.springframework.data.jpa.repository.EntityGraph
import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.Lock
import org.springframework.data.jpa.repository.Query
import org.springframework.data.jpa.repository.QueryHints
import org.springframework.data.repository.query.Param

interface PaymentRepository : JpaRepository<Payment, Long> {

    // 한 주문에 결제 시도가 여럿. 최신부터
    fun findAllByOrderIdOrderByIdDesc(orderId: Long): List<Payment>

    fun findByOrderIdAndStatus(orderId: Long, status: PaymentStatus): Payment?

    fun existsByOrderIdAndStatusIn(orderId: Long, statuses: Collection<PaymentStatus>): Boolean

    // 결제 취소를 시작한 적이 있는 주문인지 확인
    fun existsByOrderIdAndCancelIdempotencyKeyIsNotNull(orderId: Long): Boolean

    fun findAllByOrderIdInAndStatusIn(orderIds: Collection<Long>, statuses: Collection<PaymentStatus>): List<Payment>

    // 상태를 바꾸기 전에 지금 행을 잠그고 읽음
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    fun findWithLockById(id: Long): Payment?

    // 잠그지 않는 상태별 조회
    fun findAllByStatusAndRequestedAtBefore(status: PaymentStatus, cutoff: Instant): List<Payment>

    // 대행사 기록과 대조할 때는 그날 승인된 결제만 본다
    fun findAllByStatusInAndApprovedAtBetween(
        statuses: Collection<PaymentStatus>,
        from: Instant,
        to: Instant,
    ): List<Payment>

    // 결제와 주문의 상태로 찾은 결제. 주문도 같이 읽음
    @EntityGraph(attributePaths = ["order"])
    fun findAllByStatusAndOrderStatusInOrderByIdAsc(
        status: PaymentStatus,
        orderStatuses: Collection<OrderStatus>,
        limit: Limit,
    ): List<Payment>

    // 취소를 시작한 지 오래됐는데 주문이 그 상태로 남은 결제. 주문도 같이 읽음
    @EntityGraph(attributePaths = ["order"])
    fun findAllByStatusInAndOrderStatusAndCancelRequestedAtBeforeOrderByIdAsc(
        statuses: Collection<PaymentStatus>,
        orderStatus: OrderStatus,
        cutoff: Instant,
        limit: Limit,
    ): List<Payment>

    // 결과를 모르는 결제. 다른 워커가 잡은 행은 건너뛴다
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @QueryHints(QueryHint(name = "jakarta.persistence.lock.timeout", value = "-2"))
    @Query("select p from Payment p where p.status = :status and p.requestedAt < :cutoff order by p.id")
    fun findStale(
        @Param("status") status: PaymentStatus,
        @Param("cutoff") cutoff: Instant,
        limit: Limit,
    ): List<Payment>
}
