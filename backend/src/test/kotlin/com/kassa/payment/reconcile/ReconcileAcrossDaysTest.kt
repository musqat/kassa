package com.kassa.payment.reconcile

import com.kassa.catalog.domain.Category
import com.kassa.catalog.domain.Product
import com.kassa.catalog.repository.CategoryRepository
import com.kassa.catalog.repository.ProductRepository
import com.kassa.common.security.TokenIssuer
import com.kassa.payment.gateway.FakePaymentGateway
import com.kassa.payment.service.PaymentResultChecker
import com.kassa.support.IntegrationTest
import com.kassa.support.MutableClock
import com.kassa.support.MutableClockConfig
import com.kassa.user.domain.Role
import com.kassa.user.domain.User
import com.kassa.user.repository.UserRepository
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc
import org.springframework.context.annotation.Import
import org.springframework.http.MediaType
import org.springframework.security.crypto.password.PasswordEncoder
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.post
import java.time.Duration
import java.time.Instant
import java.time.LocalDate

// 승인한 날과 취소 · 확정한 날이 다른 결제의 대조
@AutoConfigureMockMvc
@Import(MutableClockConfig::class)
class ReconcileAcrossDaysTest : IntegrationTest() {

    @Autowired private lateinit var mockMvc: MockMvc
    @Autowired private lateinit var productRepository: ProductRepository
    @Autowired private lateinit var categoryRepository: CategoryRepository
    @Autowired private lateinit var userRepository: UserRepository
    @Autowired private lateinit var diffRepository: ReconcileDiffRepository
    @Autowired private lateinit var passwordEncoder: PasswordEncoder
    @Autowired private lateinit var tokenIssuer: TokenIssuer
    @Autowired private lateinit var gateway: FakePaymentGateway
    @Autowired private lateinit var reconcileService: ReconcileService
    @Autowired private lateinit var checker: PaymentResultChecker
    @Autowired private lateinit var clock: MutableClock

    private lateinit var water: Product
    private lateinit var token: String

    @BeforeEach
    fun setUp() {
        gateway.reset()
        clock.reset()

        val category = categoryRepository.save(Category("음료"))
        water = productRepository.save(Product(category, "생수", 4_800, stock = 100))

        val user = userRepository.save(
            User("hong01", "a@example.com", passwordEncoder.encode("abcd1234")!!, "홍길동")
                .apply { verifyEmail(Instant.now()) },
        )
        token = tokenIssuer.issue(user.id!!, Role.USER, Instant.now()).value
    }

    private fun today(): LocalDate = LocalDate.ofInstant(clock.instant(), ReconcileService.KST)

    private fun placeOrder(): String {
        mockMvc.post("/api/cart/items") {
            header("Authorization", "Bearer $token")
            contentType = MediaType.APPLICATION_JSON
            content = """{"productId":${water.id},"quantity":2}"""
        }

        val body = mockMvc.post("/api/orders") {
            header("Authorization", "Bearer $token")
            contentType = MediaType.APPLICATION_JSON
            content = """
                {
                  "receiver": "홍길동",
                  "phone": "010-1234-5678",
                  "zipcode": "06236",
                  "addr1": "서울 강남구 테헤란로 1"
                }
            """.trimIndent()
        }.andReturn().response.contentAsString

        return Regex("\"orderNo\":\"([^\"]+)\"").find(body)!!.groupValues[1]
    }

    private fun confirm(orderNo: String) {
        mockMvc.post("/api/payments/confirm") {
            header("Authorization", "Bearer $token")
            contentType = MediaType.APPLICATION_JSON
            content = """{"orderNo":"$orderNo"}"""
        }
    }

    @Test
    fun `다른 날 승인하고 취소한 결제는 양쪽이 같으면 불일치가 없다`() {
        val orderNo = placeOrder()
        confirm(orderNo)
        val paidDay = today()

        clock.advance(Duration.ofDays(1))
        mockMvc.post("/api/orders/$orderNo/cancel") {
            header("Authorization", "Bearer $token")
        }.andExpect { status { isNoContent() } }

        assertThat(reconcileService.reconcile(today())).isEqualTo(0)
        assertThat(reconcileService.reconcile(paidDay)).isEqualTo(0)
        assertThat(diffRepository.findAll()).isEmpty()
    }

    @Test
    fun `다른 날 대행사에서만 취소된 결제는 STATUS_MISMATCH`() {
        val orderNo = placeOrder()
        confirm(orderNo)

        clock.advance(Duration.ofDays(1))
        gateway.cancelPayment(orderNo, 12_600, "cancel-outside")

        assertThat(reconcileService.reconcile(today())).isEqualTo(1)

        val diff = diffRepository.findAll().single()
        assertThat(diff.kind).isEqualTo(DiffKind.STATUS_MISMATCH)
        assertThat(diff.orderNo).isEqualTo(orderNo)
    }

    @Test
    fun `결과 확인이 다음 날 정한 결제도 대행사가 승인한 날로 맞는다`() {
        val orderNo = placeOrder()
        gateway.nextResult = FakePaymentGateway.Outcome.TIMEOUT
        confirm(orderNo)
        gateway.plant(orderNo, 12_600, clock.instant())
        val paidDay = today()

        clock.advance(Duration.ofDays(1))
        checker.checkStale(Duration.ofMinutes(3))

        assertThat(reconcileService.reconcile(paidDay)).isEqualTo(0)
        assertThat(reconcileService.reconcile(today())).isEqualTo(0)
    }
}
