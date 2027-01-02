package com.kassa.order

import com.kassa.catalog.domain.Category
import com.kassa.catalog.domain.Product
import com.kassa.catalog.repository.CategoryRepository
import com.kassa.catalog.repository.ProductRepository
import com.kassa.common.security.TokenIssuer
import com.kassa.support.IntegrationTest
import com.kassa.support.awaitLockWait
import com.kassa.user.domain.Role
import com.kassa.user.domain.User
import com.kassa.user.repository.UserRepository
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc
import org.springframework.http.HttpHeaders
import org.springframework.http.MediaType
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.ResultActionsDsl
import org.springframework.test.web.servlet.delete
import org.springframework.test.web.servlet.get
import org.springframework.test.web.servlet.options
import org.springframework.test.web.servlet.post
import org.springframework.test.web.servlet.put
import org.springframework.transaction.support.TransactionTemplate
import java.time.Instant
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

@AutoConfigureMockMvc
class AddressControllerTest : IntegrationTest() {

    @Autowired private lateinit var mockMvc: MockMvc
    @Autowired private lateinit var productRepository: ProductRepository
    @Autowired private lateinit var categoryRepository: CategoryRepository
    @Autowired private lateinit var userRepository: UserRepository
    @Autowired private lateinit var tokenIssuer: TokenIssuer
    @Autowired private lateinit var jdbcTemplate: JdbcTemplate
    @Autowired private lateinit var transactionTemplate: TransactionTemplate

    private lateinit var water: Product
    private lateinit var token: String

    @BeforeEach
    fun setUp() {
        water = productRepository.save(Product(categoryRepository.save(Category("음료")), "생수", 4_800, stock = 10))
        token = newMember("hong01")
    }

    private fun newMember(loginId: String): String {
        val user = userRepository.save(User(loginId, "$loginId@example.com", "!", "홍길동").apply { verifyEmail(Instant.now()) })
        return tokenIssuer.issue(user.id!!, Role.USER, Instant.now()).value
    }

    private fun find(withToken: String = token): ResultActionsDsl = mockMvc.get("/api/users/me/address") {
        header("Authorization", "Bearer $withToken")
    }

    private fun save(addr1: String, phone: String = "010-1234-5678"): ResultActionsDsl =
        mockMvc.put("/api/users/me/address") {
            header("Authorization", "Bearer $token")
            contentType = MediaType.APPLICATION_JSON
            content = """{"receiver":"홍길동","phone":"$phone","zipcode":"06236","addr1":"$addr1","addr2":"10층"}"""
        }

    private fun order(addr1: String, saveAddress: Boolean): ResultActionsDsl {
        mockMvc.post("/api/cart/items") {
            header("Authorization", "Bearer $token")
            contentType = MediaType.APPLICATION_JSON
            content = """{"productId":${water.id},"quantity":1}"""
        }
        return mockMvc.post("/api/orders") {
            header("Authorization", "Bearer $token")
            contentType = MediaType.APPLICATION_JSON
            content = """
                {"receiver":"김철수","phone":"010-9999-8888","zipcode":"48058","addr1":"$addr1","saveAddress":$saveAddress}
            """.trimIndent()
        }
    }

    private fun savedCount(): Int = jdbcTemplate.queryForObject("select count(*) from address", Int::class.java)!!

    @Test
    fun `저장한 배송지가 없으면 204`() {
        find().andExpect { status { isNoContent() } }
    }

    @Test
    fun `저장하면 가리지 않은 값으로 돌려준다`() {
        save("서울 강남구 테헤란로 1").andExpect { status { isNoContent() } }

        find().andExpect {
            status { isOk() }
            jsonPath("$.receiver") { value("홍길동") }
            jsonPath("$.phone") { value("010-1234-5678") }
            jsonPath("$.zipcode") { value("06236") }
            jsonPath("$.addr1") { value("서울 강남구 테헤란로 1") }
            jsonPath("$.addr2") { value("10층") }
        }
    }

    @Test
    fun `다시 저장하면 앞 배송지를 바꾼다`() {
        save("서울 강남구 테헤란로 1")
        save("부산 해운대구 센텀로 2")

        find().andExpect { jsonPath("$.addr1") { value("부산 해운대구 센텀로 2") } }
        assertThat(savedCount()).isEqualTo(1)
    }

    @Test
    fun `저장을 고르고 주문하면 기본 배송지가 바뀐다`() {
        save("서울 강남구 테헤란로 1")

        order("부산 해운대구 센텀로 2", saveAddress = true).andExpect { status { isCreated() } }

        find().andExpect {
            jsonPath("$.receiver") { value("김철수") }
            jsonPath("$.addr1") { value("부산 해운대구 센텀로 2") }
            jsonPath("$.addr2") { value(null) }
        }
        assertThat(savedCount()).isEqualTo(1)
    }

    @Test
    fun `저장을 고르지 않고 주문하면 기본 배송지는 그대로다`() {
        save("서울 강남구 테헤란로 1")

        order("부산 해운대구 센텀로 2", saveAddress = false).andExpect { status { isCreated() } }

        find().andExpect { jsonPath("$.addr1") { value("서울 강남구 테헤란로 1") } }
    }

    @Test
    fun `삭제하면 남지 않는다`() {
        save("서울 강남구 테헤란로 1")

        mockMvc.delete("/api/users/me/address") { header("Authorization", "Bearer $token") }
            .andExpect { status { isNoContent() } }

        find().andExpect { status { isNoContent() } }
        assertThat(savedCount()).isZero()
    }

    @Test
    fun `다른 회원의 배송지는 보이지 않는다`() {
        save("서울 강남구 테헤란로 1")

        find(newMember("kim01")).andExpect { status { isNoContent() } }
    }

    @Test
    fun `휴대폰 번호 형식이 아니면 400`() {
        save("서울 강남구 테헤란로 1", phone = "12345").andExpect {
            status { isBadRequest() }
            jsonPath("$.code") { value("COMMON_001") }
        }
    }

    @Test
    fun `토큰이 없으면 401`() {
        mockMvc.get("/api/users/me/address").andExpect { status { isUnauthorized() } }
    }

    @Test
    fun `프런트 주소에서 PUT 을 보낼 수 있다`() {
        mockMvc.options("/api/users/me/address") {
            header(HttpHeaders.ORIGIN, "http://localhost:3000")
            header(HttpHeaders.ACCESS_CONTROL_REQUEST_METHOD, "PUT")
        }.andExpect { status { isOk() } }
    }

    @Test
    fun `두 화면에서 함께 저장해도 한 행만 남는다`() {
        val pool = Executors.newSingleThreadExecutor()

        val late = transactionTemplate.execute {
            userRepository.findByLoginIdForUpdate("hong01")
            pool.submit<Int> { save("부산 해운대구 센텀로 2").andReturn().response.status }.also {
                jdbcTemplate.awaitLockWait()
                save("서울 강남구 테헤란로 1")
            }
        }!!

        assertThat(late.get(10, TimeUnit.SECONDS)).isEqualTo(204)
        assertThat(savedCount()).isEqualTo(1)
        find().andExpect { jsonPath("$.addr1") { value("부산 해운대구 센텀로 2") } }
        pool.shutdown()
    }

    @Test
    fun `탈퇴와 겹친 저장은 401 이고 배송지가 남지 않는다`() {
        val pool = Executors.newSingleThreadExecutor()

        val late = transactionTemplate.execute {
            val user = userRepository.findByLoginIdForUpdate("hong01")!!
            pool.submit<Int> { save("서울 강남구 테헤란로 1").andReturn().response.status }.also {
                jdbcTemplate.awaitLockWait()
                user.withdraw(Instant.now())
            }
        }!!

        assertThat(late.get(10, TimeUnit.SECONDS)).isEqualTo(401)
        assertThat(savedCount()).isZero()
        pool.shutdown()
    }
}
