package com.kassa.user.repository

import com.kassa.user.domain.User
import jakarta.persistence.LockModeType
import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.Lock
import org.springframework.data.jpa.repository.Query
import org.springframework.data.repository.query.Param

interface UserRepository : JpaRepository<User, Long> {

    fun findByLoginId(loginId: String): User?

    fun existsByLoginId(loginId: String): Boolean

    fun existsByLoginIdAndEmailVerifiedAtIsNotNull(loginId: String): Boolean

    fun findByEmail(email: String): User?

    fun existsByEmail(email: String): Boolean

    // 회원을 고치기 전에 행을 잠그고 읽음. 비밀번호와 로그인 실패 횟수를 옛 값으로 덮어쓰지 않음
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select u from User u where u.id = :id")
    fun findForUpdate(@Param("id") id: Long): User?

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select u from User u where u.loginId = :loginId")
    fun findByLoginIdForUpdate(@Param("loginId") loginId: String): User?

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select u from User u where u.email = :email")
    fun findByEmailForUpdate(@Param("email") email: String): User?
}
