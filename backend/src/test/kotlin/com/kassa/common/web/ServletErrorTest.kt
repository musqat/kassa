package com.kassa.common.web

import com.kassa.TestcontainersConfiguration
import com.kassa.common.security.TokenIssuer
import com.kassa.payment.inbox.WebhookInboxRepository
import com.kassa.support.FakeEmailSenderConfig
import com.kassa.user.domain.Role
import com.kassa.user.repository.UserRepository
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.mockito.Mockito.doThrow
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.test.web.server.LocalServerPort
import org.springframework.context.annotation.Import
import org.springframework.dao.DataAccessResourceFailureException
import org.springframework.test.context.ActiveProfiles
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean
import java.io.ByteArrayInputStream
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.time.Instant

// 서블릿 필터에서 난 실패의 응답. MockMvc 는 오류 디스패치를 하지 않아 실제 포트로 확인
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ActiveProfiles("test")
@Import(TestcontainersConfiguration::class, FakeEmailSenderConfig::class)
class ServletErrorTest {

    @LocalServerPort private var port: Int = 0
    @Autowired private lateinit var tokenIssuer: TokenIssuer
    @Autowired private lateinit var inboxRepository: WebhookInboxRepository
    @MockitoSpyBean private lateinit var userRepository: UserRepository

    private val client = HttpClient.newHttpClient()

    private fun send(path: String, edit: HttpRequest.Builder.() -> Unit): HttpResponse<String> =
        client.send(
            HttpRequest.newBuilder(URI("http://localhost:$port$path")).apply(edit).build(),
            HttpResponse.BodyHandlers.ofString(),
        )

    @Test
    fun `토큰을 확인하다 DB 가 실패하면 401 이 아니라 500`() {
        val token = tokenIssuer.issue(1, Role.USER, Instant.now()).value
        doThrow(DataAccessResourceFailureException("연결 실패")).`when`(userRepository).findById(1L)

        val response = send("/api/users/me") { header("Authorization", "Bearer $token") }

        assertThat(response.statusCode()).isEqualTo(500)
    }

    @Test
    fun `큰 본문은 413 이고 저장하지 않는다`() {
        val before = inboxRepository.count()

        val response = send("/api/payments/webhook") {
            header("Content-Type", "application/json")
            POST(HttpRequest.BodyPublishers.ofString("a".repeat(1_000_000)))
        }

        assertThat(response.statusCode()).isEqualTo(413)
        assertThat(inboxRepository.count()).isEqualTo(before)
    }

    @Test
    fun `길이를 알리지 않은 큰 본문도 저장하지 않는다`() {
        val before = inboxRepository.count()

        val response = send("/api/payments/webhook") {
            header("Content-Type", "application/json")
            POST(HttpRequest.BodyPublishers.ofInputStream { ByteArrayInputStream(ByteArray(1_000_000) { 'a'.code.toByte() }) })
        }

        assertThat(response.statusCode()).isEqualTo(413)
        assertThat(inboxRepository.count()).isEqualTo(before)
    }

    @Test
    fun `JSON 요청도 본문이 크면 413`() {
        val response = send("/api/auth/login") {
            header("Content-Type", "application/json")
            POST(HttpRequest.BodyPublishers.ofString("""{"loginId":"${"a".repeat(1_000_000)}","password":"x"}"""))
        }

        assertThat(response.statusCode()).isEqualTo(413)
    }
}
