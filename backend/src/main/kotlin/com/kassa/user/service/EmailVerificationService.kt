package com.kassa.user.service

import com.kassa.common.error.BusinessException
import com.kassa.common.error.ErrorCode
import com.kassa.user.domain.EmailTokenPurpose
import com.kassa.user.domain.User
import com.kassa.user.repository.UserRepository
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.time.Clock
import java.time.Instant

@Service
class EmailVerificationService(
    private val userRepository: UserRepository,
    private val emailTokenService: EmailTokenService,
    private val accountMailer: AccountMailer,
    private val clock: Clock,
) {

    // 인증 메일 발송. 리턴은 보냈는지 여부, 발송 제한에 걸리면 false
    @Transactional
    fun sendVerification(user: User, now: Instant): Boolean {
        if (emailTokenService.isRateLimited(user.id!!, EmailTokenPurpose.VERIFY_EMAIL, now)) return false

        val rawToken = emailTokenService.issue(user.id!!, EmailTokenPurpose.VERIFY_EMAIL, now)

        accountMailer.sendVerification(user.email, user.loginId, rawToken)
        return true
    }

    /** 응답은 항상 같다. 미인증 회원에게만 보낸다 */
    @Transactional
    fun resend(email: String) {
        val now = Instant.now(clock)
        val user = userRepository.findByEmail(email.trim().lowercase())?: return

        if (user.isEmailVerified()){
            return
        }

        sendVerification(user, now)
    }

    @Transactional
    fun confirm(rawToken: String) {
        val now = Instant.now(clock)
        val id = emailTokenService.consume(rawToken, EmailTokenPurpose.VERIFY_EMAIL, now)

        val user = userRepository.findForUpdate(id) ?: throw BusinessException(ErrorCode.INVALID_EMAIL_TOKEN)

        user.verifyEmail(now)
    }
}
