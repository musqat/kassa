package com.kassa.user.service

import com.kassa.cart.repository.CartItemRepository
import com.kassa.common.error.BusinessException
import com.kassa.common.error.ErrorCode
import com.kassa.order.repository.AddressRepository
import com.kassa.user.domain.User
import com.kassa.user.dto.SignupRequest
import com.kassa.user.dto.UserResponse
import com.kassa.user.repository.EmailTokenRepository
import com.kassa.user.repository.UserRepository
import org.springframework.dao.DataIntegrityViolationException
import org.springframework.data.repository.findByIdOrNull
import org.springframework.security.crypto.password.PasswordEncoder
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.time.Clock
import java.time.Instant

@Service
class UserService(
    private val userRepository: UserRepository,
    private val passwordEncoder: PasswordEncoder,
    private val emailVerificationService: EmailVerificationService,
    private val emailTokenRepository: EmailTokenRepository,
    private val cartItemRepository: CartItemRepository,
    private val addressRepository: AddressRepository,
    private val clock: Clock,
) {

    /** 인증된 회원의 이메일·아이디면 409. 미인증 회원이 쥔 이메일·아이디는 풀어 준다. 방금 인증 메일을 보낸 이메일이면 429 */
    @Transactional
    fun signUp(request: SignupRequest) {
        val now = Instant.now(clock)
        val email = request.email.trim().lowercase()

        val existing = userRepository.findByEmailForUpdate(email)

        if (existing != null && existing.isEmailVerified()) throw BusinessException(ErrorCode.EMAIL_DUPLICATED)

        val idOwner = userRepository.findByLoginIdForUpdate(request.loginId)
        if (idOwner != null && idOwner.id != existing?.id) {
            if (idOwner.isEmailVerified()) {
                throw BusinessException(ErrorCode.LOGIN_ID_DUPLICATED)
            }

            emailTokenRepository.deleteAllByUserId(idOwner.id!!)
            userRepository.delete(idOwner)

            userRepository.flush()
        }

        val passwordHash = passwordEncoder.encode(request.password)!!

        if (existing == null) {
            val savedUser = save(User(request.loginId, email, passwordHash, request.name))
            emailVerificationService.sendVerification(savedUser, now)
        } else {
            existing.overwriteSignup(request.loginId, passwordHash, request.name)
            save(existing)
            // 새 메일을 못 보내면 가입 전체를 되돌림. 먼저 보낸 링크는 그때의 아이디로만 열림
            if (!emailVerificationService.sendVerification(existing, now)) {
                throw BusinessException(
                    ErrorCode.TOO_MANY_REQUESTS,
                    "이 이메일로 인증 메일을 보낸 지 얼마 안 됐습니다. 잠시 뒤 다시 가입해 주세요",
                )
            }
        }
    }

    // 동시에 같은 값으로 가입하면 유니크 제약에서 걸린다
    private fun save(user: User): User =
        try {
            userRepository.saveAndFlush(user)
        } catch (e: DataIntegrityViolationException) {
            val code = if (e.message?.contains("uk_users_login_id") == true) {
                ErrorCode.LOGIN_ID_DUPLICATED
            } else {
                ErrorCode.EMAIL_DUPLICATED
            }
            throw BusinessException(code)
        }

    @Transactional(readOnly = true)
    fun isLoginIdAvailable(loginId: String): Boolean =
        !userRepository.existsByLoginIdAndEmailVerifiedAtIsNotNull(loginId)

    @Transactional
    fun changeName(userId: Long, name: String) {
        val user = userRepository.findForUpdate(userId) ?: throw BusinessException(ErrorCode.UNAUTHORIZED)

        user.changeName(name.trim())
    }

    /** 바꾸면 모든 기기의 토큰이 무효가 된다 */
    @Transactional(noRollbackFor = [BusinessException::class])
    fun changePassword(userId: Long, currentPassword: String, newPassword: String) {
        val now = Instant.now(clock)
        val user = userRepository.findForUpdate(userId) ?: throw BusinessException(ErrorCode.UNAUTHORIZED)

        checkPassword(user, currentPassword, now)

        user.changePassword(passwordEncoder.encode(newPassword)!!, now)
    }

    /** 비밀번호를 한 번 더 확인하고 개인정보를 지운다 */
    @Transactional(noRollbackFor = [BusinessException::class])
    fun withdraw(userId: Long, password: String) {
        val now = Instant.now(clock)

        val user = userRepository.findForUpdate(userId) ?: throw BusinessException(ErrorCode.UNAUTHORIZED)

        checkPassword(user, password, now)

        emailTokenRepository.deleteAllByUserId(userId)
        cartItemRepository.deleteAllByUserId(userId)
        addressRepository.deleteAllByUserId(userId)

        user.withdraw(now)
    }

    // 틀린 횟수는 로그인과 같이 셈. 잠긴 동안은 맞는 비밀번호도 423
    private fun checkPassword(user: User, password: String, now: Instant) {
        if (user.isLocked(now)) throw BusinessException(ErrorCode.ACCOUNT_LOCKED)

        if (!passwordEncoder.matches(password, user.passwordHash)) {
            user.recordLoginFailure(now)
            throw BusinessException(ErrorCode.PASSWORD_MISMATCH)
        }
        user.recordLoginSuccess()
    }

    // 회원이 없으면 401
    @Transactional(readOnly = true)
    fun me(userId: Long): UserResponse {
        val user = userRepository.findByIdOrNull(userId) ?: throw BusinessException(ErrorCode.UNAUTHORIZED)
        return UserResponse.from(user)
    }
}
