package com.kassa.payment.reconcile

import java.time.LocalDate
import org.springframework.data.jpa.repository.JpaRepository

interface ReconcileRunRepository : JpaRepository<ReconcileRun, LocalDate>
