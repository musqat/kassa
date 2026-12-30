package com.kassa.payment.reconcile

import com.kassa.support.IntegrationTest
import com.kassa.support.MutableClock
import com.kassa.support.MutableClockConfig
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.context.annotation.Import
import java.time.Duration
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZonedDateTime

@Import(MutableClockConfig::class)
class ReconcileCatchUpTest : IntegrationTest() {

    @Autowired
    private lateinit var reconcileService: ReconcileService

    @Autowired
    private lateinit var runRepository: ReconcileRunRepository

    @Autowired
    private lateinit var clock: MutableClock

    @BeforeEach
    fun setUp() {
        clock.reset()
    }

    /** 다음에 오는 서울 시각 time 까지 시계를 민다 */
    private fun advanceTo(time: LocalTime) {
        val now = ZonedDateTime.ofInstant(clock.instant(), ReconcileService.KST)
        var target = now.with(time)
        if (!target.isAfter(now)) {
            target = target.plusDays(1)
        }
        clock.advance(Duration.between(now, target))
    }

    private fun today(): LocalDate = LocalDate.ofInstant(clock.instant(), ReconcileService.KST)

    @Test
    fun `대조할 때가 지났는데 돌리지 않은 날짜를 모두 대조하고 기록한다`() {
        advanceTo(LocalTime.of(5, 0))

        assertThat(reconcileService.reconcileMissed()).isEqualTo(ReconcileService.LOOKBACK_DAYS)
        assertThat(runRepository.existsById(today().minusDays(1))).isTrue()

        assertThat(reconcileService.reconcileMissed()).isEqualTo(0)
    }

    @Test
    fun `새벽 4시 30분 전에는 전날을 대조하지 않는다`() {
        advanceTo(LocalTime.of(4, 0))
        reconcileService.reconcileMissed()

        assertThat(runRepository.existsById(today().minusDays(1))).isFalse()

        clock.advance(Duration.ofMinutes(31))

        assertThat(reconcileService.reconcileMissed()).isEqualTo(1)
        assertThat(runRepository.existsById(today().minusDays(1))).isTrue()
    }

    @Test
    fun `며칠 멈춰 있다 깨어나면 놓친 날짜를 대조한다`() {
        advanceTo(LocalTime.of(5, 0))
        reconcileService.reconcileMissed()

        clock.advance(Duration.ofDays(3))

        assertThat(reconcileService.reconcileMissed()).isEqualTo(3)
        assertThat(runRepository.existsById(today().minusDays(1))).isTrue()
    }
}
