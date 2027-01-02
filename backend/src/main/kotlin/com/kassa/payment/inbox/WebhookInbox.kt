package com.kassa.payment.inbox

import com.kassa.common.crypto.PersonalDataCipher
import jakarta.persistence.Column
import jakarta.persistence.Convert
import jakarta.persistence.Entity
import jakarta.persistence.EnumType
import jakarta.persistence.Enumerated
import jakarta.persistence.GeneratedValue
import jakarta.persistence.GenerationType
import jakarta.persistence.Id
import java.time.Instant

// 받은 웹훅 원문과 처리 상태
@Entity
class WebhookInbox(
    eventId: String,
    payload: String,
    headers: String,
    status: InboxStatus,
) {
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    var id: Long? = null
        protected set

    // Standard Webhooks 의 webhook-id. 유니크 제약이 중복 수신을 막는다
    var eventId: String = eventId
        protected set

    @Convert(converter = PersonalDataCipher::class)
    var payload: String = payload
        protected set

    var headers: String = headers
        protected set

    @Enumerated(EnumType.STRING)
    var status: InboxStatus = status
        protected set

    var attemptCount: Int = 0
        protected set

    var error: String? = null
        protected set

    @Column(insertable = false, updatable = false)
    var receivedAt: Instant = Instant.now()
        protected set

    var processedAt: Instant? = null
        protected set

    /** 처리 완료 저장 */
    fun done(now: Instant) {
        status = InboxStatus.DONE
        processedAt = now
        error = null
    }

    /** 실패 사유와 시도 횟수 저장. RECEIVED 로 남아 다음 주기에 다시 처리 */
    fun retryLater(reason: String) {
        attemptCount += 1
        error = reason.take(255)
    }

    /** 처리 중단 저장. 처리 대상은 RECEIVED 뿐 */
    fun giveUp(reason: String, now: Instant) {
        status = InboxStatus.FAILED
        processedAt = now
        error = reason.take(255)
    }
}
