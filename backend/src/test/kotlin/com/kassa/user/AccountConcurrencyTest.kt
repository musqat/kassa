package com.kassa.user

import com.kassa.common.crypto.PersonalDataCipher
import com.kassa.support.IntegrationTest
import com.kassa.support.awaitLockWait
import com.kassa.user.domain.User
import com.kassa.user.repository.UserRepository
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc
import org.springframework.http.MediaType
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.security.crypto.password.PasswordEncoder
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.post
import org.springframework.transaction.support.TransactionTemplate
import java.time.Instant
import java.util.concurrent.CountDownLatch
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

// 같은 계정을 여러 요청이 함께 고치는 경우
@AutoConfigureMockMvc
class AccountConcurrencyTest : IntegrationTest() {

    @Autowired private lateinit var mockMvc: MockMvc
    @Autowired private lateinit var userRepository: UserRepository
    @Autowired private lateinit var passwordEncoder: PasswordEncoder
    @Autowired private lateinit var jdbcTemplate: JdbcTemplate
    @Autowired private lateinit var transactionTemplate: TransactionTemplate
    @Autowired private lateinit var cipher: PersonalDataCipher

    private lateinit var pool: ExecutorService

    @BeforeEach
    fun setUp() {
        pool = Executors.newFixedThreadPool(ATTEMPTS)
        userRepository.save(
            User("hong01", "a@example.com", passwordEncoder.encode("abcd1234")!!, "홍길동")
                .apply { verifyEmail(Instant.now()) },
        )
    }

    @AfterEach
    fun tearDown() {
        pool.shutdownNow()
    }

    private fun login(password: String): Int = mockMvc.post("/api/auth/login") {
        contentType = MediaType.APPLICATION_JSON
        content = """{"loginId":"hong01","password":"$password"}"""
    }.andReturn().response.status

    private fun signUp(loginId: String, email: String): Int = mockMvc.post("/api/users") {
        contentType = MediaType.APPLICATION_JSON
        content = """{"loginId":"$loginId","email":"$email","password":"abcd1234","name":"홍길동"}"""
    }.andReturn().response.status

    @Test
    fun `비밀번호를 바꾸는 사이 로그인에 실패해도 새 비밀번호가 남는다`() {
        val changed = passwordEncoder.encode("newpass1234")!!

        val late = transactionTemplate.execute {
            jdbcTemplate.update("update users set password_hash = ? where login_id = 'hong01'", changed)
            pool.submit<Int> { login("wrong1234") }.also { jdbcTemplate.awaitLockWait() }
        }!!

        assertThat(late.get(10, TimeUnit.SECONDS)).isEqualTo(401)
        assertThat(userRepository.findByLoginId("hong01")!!.passwordHash).isEqualTo(changed)
    }

    @Test
    fun `틀린 비밀번호를 한꺼번에 보내도 다섯 번째에 잠긴다`() {
        val start = CountDownLatch(1)
        val answers = (1..ATTEMPTS).map {
            pool.submit<Int> {
                start.await()
                login("wrong1234")
            }
        }
        start.countDown()

        assertThat(answers.map { it.get(20, TimeUnit.SECONDS) }.count { it == 401 }).isEqualTo(4)
        assertThat(userRepository.findByLoginId("hong01")!!.isLocked(Instant.now())).isTrue()
    }

    @Test
    fun `미인증 회원이 다시 가입하는 사이 그 아이디가 생기면 409`() {
        signUp("kim01", "b@example.com")

        val late = transactionTemplate.execute {
            jdbcTemplate.update(
                "insert into users (login_id, email, password_hash, name, email_verified_at) values ('kim02', 'c@example.com', '!', ?, now())",
                cipher.encrypt("김철수"),
            )
            pool.submit<Int> { signUp("kim02", "b@example.com") }.also { jdbcTemplate.awaitLockWait() }
        }!!

        assertThat(late.get(10, TimeUnit.SECONDS)).isEqualTo(409)
    }

    private companion object {
        const val ATTEMPTS = 10
    }
}
