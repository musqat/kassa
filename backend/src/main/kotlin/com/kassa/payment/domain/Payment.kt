package com.kassa.payment.domain

import com.kassa.order.domain.Order
import jakarta.persistence.Column
import jakarta.persistence.Entity
import jakarta.persistence.EnumType
import jakarta.persistence.Enumerated
import jakarta.persistence.FetchType
import jakarta.persistence.GeneratedValue
import jakarta.persistence.GenerationType
import jakarta.persistence.Id
import jakarta.persistence.JoinColumn
import jakarta.persistence.ManyToOne
import java.time.Instant

@Entity
class Payment(
    orderId: Long,
    amount: Long,
) {
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    var id: Long? = null
        protected set

    @Column(name = "order_id")
    var orderId: Long = orderId
        protected set

    // 주문 상태로 결제를 찾을 때 쓰는 읽기 전용 연관. 저장은 orderId
    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "order_id", insertable = false, updatable = false)
    var order: Order? = null
        protected set

    var amount: Long = amount
        protected set

    // 대행사가 채번한 식별자. 토스는 paymentKey
    var transactionId: String? = null
        protected set

    var method: String? = null
        protected set

    @Enumerated(EnumType.STRING)
    var status: PaymentStatus = PaymentStatus.REQUESTED
        protected set

    var cancelIdempotencyKey: String? = null
        protected set

    var cancelRequestedAt: Instant? = null
        protected set

    var failReason: String? = null
        protected set

    @Column(insertable = false, updatable = false)
    var requestedAt: Instant = Instant.now()
        protected set

    var approvedAt: Instant? = null
        protected set

    var canceledAt: Instant? = null
        protected set

    /** 승인 결과 저장. 금액과 승인 시각은 대행사 값. REQUESTED 에서만 */
    fun approve(transactionId: String, method: String?, amount: Long, approvedAt: Instant) {
        check(status == PaymentStatus.REQUESTED) { "승인할 수 없는 상태입니다: $status" }

        this.transactionId = transactionId
        this.method = method
        this.amount = amount
        status = PaymentStatus.PAID

        this.approvedAt = approvedAt
    }

    /** 실패 사유 저장. REQUESTED 에서만 */
    fun fail(reason: String) {
        check(status == PaymentStatus.REQUESTED) { "실패로 돌릴 수 없는 상태입니다: $status" }

        status = PaymentStatus.FAILED
        failReason = reason.take(255)
    }

    /** 취소 저장. PAID 에서만. 대행사 취소가 끝난 뒤 */
    fun cancel(now: Instant) {
        check(status == PaymentStatus.PAID) { "취소할 수 없는 상태입니다: $status" }

        status = PaymentStatus.CANCELED
        canceledAt = now
    }

    /** 취소 멱등키와 시작 시각 확보. 이미 있으면 그 값 */
    fun startCancel(key: String, now: Instant): String {
        cancelIdempotencyKey?.let { return it }

        cancelIdempotencyKey = key
        cancelRequestedAt = now
        return key
    }
}
