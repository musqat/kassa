package com.kassa.saga.domain

import jakarta.persistence.Entity
import jakarta.persistence.Id
import jakarta.persistence.Table
import java.time.Instant

// 사가 실행 임대. 사가 테이블의 임대 컬럼만 매핑해 사가 저장이 임대를 덮어쓰지 않음
@Entity
@Table(name = "saga_instance")
class SagaLease(
    id: Long,
) {
    @Id
    var id: Long = id
        protected set

    var leaseToken: String? = null
        protected set

    var leaseUntil: Instant? = null
        protected set

    /** 임대 확보. 비어 있거나 기한이 지난 임대만 */
    fun take(token: String, now: Instant, until: Instant): Boolean {
        val current = leaseUntil
        if (current != null && current >= now) {
            return false
        }

        leaseToken = token
        leaseUntil = until
        return true
    }

    /** 임대 연장. 토큰이 같은 임대만 */
    fun renew(token: String, until: Instant): Boolean {
        if (leaseToken != token) {
            return false
        }

        leaseUntil = until
        return true
    }

    /** 임대 반납. 토큰이 같은 임대만 */
    fun release(token: String) {
        if (leaseToken != token) {
            return
        }

        leaseToken = null
        leaseUntil = null
    }
}
