package com.kassa.payment.reconcile

import org.slf4j.LoggerFactory
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty
import org.springframework.scheduling.annotation.Scheduled
import org.springframework.stereotype.Component

private val log = LoggerFactory.getLogger(ReconcileScheduler::class.java)

// 테스트에서는 app.payment.reconcile.enabled 를 false 로 두고 서비스를 직접 부른다
@Component
@ConditionalOnProperty(
    name = ["app.payment.reconcile.enabled"],
    havingValue = "true",
    matchIfMissing = true,
)
class ReconcileScheduler(private val reconcileService: ReconcileService) {

    // 대조할 때가 지난 날짜를 주기마다 확인. 머신이 멈춰 있던 동안 놓친 날짜는 깨어난 뒤에 대조
    @Scheduled(fixedDelayString = "\${app.payment.reconcile.interval}")
    fun reconcileMissed() {
        val ran = reconcileService.reconcileMissed()
        if (ran > 0) log.info("결제 기록 대조 {}일", ran)
    }
}
