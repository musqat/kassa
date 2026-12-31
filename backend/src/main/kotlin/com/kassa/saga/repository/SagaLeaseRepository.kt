package com.kassa.saga.repository

import com.kassa.saga.domain.SagaLease
import jakarta.persistence.LockModeType
import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.Lock

interface SagaLeaseRepository : JpaRepository<SagaLease, Long> {

    // 행을 잠그고 읽음. 동시에 온 임대 요청은 하나씩 처리
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    fun findWithLockById(id: Long): SagaLease?
}
