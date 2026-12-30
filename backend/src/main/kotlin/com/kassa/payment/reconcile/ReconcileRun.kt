package com.kassa.payment.reconcile

import jakarta.persistence.Entity
import jakarta.persistence.Id
import java.time.Instant
import java.time.LocalDate

// 대조를 마친 날짜 하나
@Entity
class ReconcileRun(
    targetDate: LocalDate,
    found: Int,
    ranAt: Instant,
) {
    @Id
    var targetDate: LocalDate = targetDate
        protected set

    var found: Int = found
        protected set

    var ranAt: Instant = ranAt
        protected set
}
