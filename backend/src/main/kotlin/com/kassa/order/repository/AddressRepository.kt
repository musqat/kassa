package com.kassa.order.repository

import com.kassa.order.domain.Address
import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.Modifying
import org.springframework.data.jpa.repository.Query
import org.springframework.data.repository.query.Param

interface AddressRepository : JpaRepository<Address, Long> {

    fun findByUserIdAndIsDefaultTrue(userId: Long): Address?

    fun findAllByUserIdOrderByIdDesc(userId: Long): List<Address>

    @Modifying
    @Query("delete from Address a where a.userId = :userId")
    fun deleteAllByUserId(@Param("userId") userId: Long)
}
