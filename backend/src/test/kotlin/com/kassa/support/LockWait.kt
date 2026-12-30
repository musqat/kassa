package com.kassa.support

import org.springframework.jdbc.core.JdbcTemplate
import java.util.concurrent.TimeUnit

// 다른 트랜잭션이 잠금을 기다릴 때까지 대기
fun JdbcTemplate.awaitLockWait() {
    val until = System.nanoTime() + TimeUnit.SECONDS.toNanos(5)
    while (System.nanoTime() < until) {
        val waiting = queryForObject(
            "select count(*) from pg_stat_activity where datname = current_database() and wait_event_type = 'Lock'",
            Int::class.java,
        )!!
        if (waiting > 0) return
        Thread.sleep(20)
    }
    error("잠금을 기다리는 트랜잭션이 없습니다")
}
