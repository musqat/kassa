package com.kassa.admin

import com.kassa.catalog.domain.Category
import com.kassa.catalog.domain.Product
import com.kassa.catalog.repository.CategoryRepository
import com.kassa.catalog.repository.ProductRepository
import com.kassa.common.security.TokenIssuer
import com.kassa.order.domain.OrderStatus
import com.kassa.order.repository.OrderRepository
import com.kassa.payment.domain.PaymentStatus
import com.kassa.payment.gateway.FakePaymentGateway
import com.kassa.payment.gateway.GatewayStatus
import com.kassa.payment.repository.PaymentRepository
import com.kassa.saga.SagaRecorder
import com.kassa.saga.domain.SagaStatus
import com.kassa.saga.repository.SagaInstanceRepository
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
import org.springframework.test.web.servlet.ResultActionsDsl
import org.springframework.test.web.servlet.get
import org.springframework.test.web.servlet.post
import java.time.Duration
import java.time.Instant

@AutoConfigureMockMvc
@Import(MutableClockConfig::class)
class AdminAttentionCloseTest : IntegrationTest() {

    @Autowired private lateinit var mockMvc: MockMvc
    @Autowired private lateinit var orderRepository: OrderRepository
    @Autowired private lateinit var paymentRepository: PaymentRepository
    @Autowired private lateinit var instanceRepository: SagaInstanceRepository
    @Autowired private lateinit var productRepository: ProductRepository
    @Autowired private lateinit var categoryRepository: CategoryRepository
    @Autowired private lateinit var userRepository: UserRepository
    @Autowired private lateinit var passwordEncoder: PasswordEncoder
    @Autowired private lateinit var tokenIssuer: TokenIssuer
    @Autowired private lateinit var gateway: FakePaymentGateway
    @Autowired private lateinit var recorder: SagaRecorder
    @Autowired private lateinit var clock: MutableClock

    private lateinit var water: Product
    private lateinit var adminToken: String
    private lateinit var userToken: String

    @BeforeEach
    fun setUp() {
        gateway.reset()
        clock.reset()
        val category = categoryRepository.save(Category("음료"))
        water = productRepository.save(Product(category, "생수", 4_800, stock = 10))

        adminToken = tokenFor("admin01", "admin@kassa.local", Role.ADMIN)
        userToken = tokenFor("hong01", "a@kassa.local", Role.USER)
    }

    private fun tokenFor(loginId: String, email: String, role: Role): String {
        val user = userRepository.save(
            User(loginId, email, passwordEncoder.encode("abcd1234")!!, "홍길동")
                .apply {
                    verifyEmail(Instant.now())
                    if (role == Role.ADMIN) promote()
                },
        )
        return tokenIssuer.issue(user.id!!, role, Instant.now()).value
    }

    private fun placeOrder(): String {
        mockMvc.post("/api/cart/items") {
            header("Authorization", "Bearer $userToken")
            contentType = MediaType.APPLICATION_JSON
            content = """{"productId":${water.id},"quantity":2}"""
        }

        val body = mockMvc.post("/api/orders") {
            header("Authorization", "Bearer $userToken")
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
            header("Authorization", "Bearer $userToken")
            contentType = MediaType.APPLICATION_JSON
            content = """{"orderNo":"$orderNo"}"""
        }
    }

    private fun close(orderNo: String, token: String = adminToken): ResultActionsDsl =
        mockMvc.post("/api/admin/attention/$orderNo/close") {
            header("Authorization", "Bearer $token")
        }

    private fun paymentOf(orderNo: String) =
        paymentRepository.findAllByOrderIdOrderByIdDesc(orderRepository.findByOrderNo(orderNo)!!.id!!).single()

    @Test
    fun `취소가 실패해 멈춘 주문을 정리하면 결제를 취소하고 주문을 닫는다`() {
        val orderNo = placeOrder()
        gateway.reset()
        gateway.amountOverride = 100
        gateway.cancelFailCount = 99
        confirm(orderNo)
        assertThat(instanceRepository.findByOrderNo(orderNo)!!.status).isEqualTo(SagaStatus.NEEDS_ATTENTION)

        gateway.cancelFailCount = 0
        close(orderNo).andExpect { status { isNoContent() } }

        assertThat(gateway.getPayment(orderNo)!!.status).isEqualTo(GatewayStatus.CANCELED)
        assertThat(paymentOf(orderNo).status).isEqualTo(PaymentStatus.CANCELED)
        assertThat(orderRepository.findByOrderNo(orderNo)!!.status).isEqualTo(OrderStatus.FAILED)
        assertThat(instanceRepository.findByOrderNo(orderNo)!!.status).isEqualTo(SagaStatus.FAILED)
        assertThat(productRepository.findById(water.id!!).get().reservedStock).isEqualTo(0)

        mockMvc.get("/api/admin/attention") {
            header("Authorization", "Bearer $adminToken")
        }.andExpect { jsonPath("$.length()") { value(0) } }
    }

    @Test
    fun `대행사에 승인 기록이 없는 주문을 정리하면 결제를 실패로 두고 주문을 닫는다`() {
        val orderNo = placeOrder()
        gateway.nextResult = FakePaymentGateway.Outcome.TIMEOUT
        confirm(orderNo)
        clock.advance(Duration.ofMinutes(11))

        close(orderNo).andExpect { status { isNoContent() } }

        assertThat(paymentOf(orderNo).status).isEqualTo(PaymentStatus.FAILED)
        assertThat(orderRepository.findByOrderNo(orderNo)!!.status).isEqualTo(OrderStatus.FAILED)
        assertThat(instanceRepository.findByOrderNo(orderNo)!!.status).isEqualTo(SagaStatus.FAILED)
    }

    @Test
    fun `대행사에 승인된 결제가 있는 주문을 정리하면 취소하고 닫는다`() {
        val orderNo = placeOrder()
        gateway.nextResult = FakePaymentGateway.Outcome.TIMEOUT
        confirm(orderNo)
        gateway.plant(orderNo, 12_600, Instant.now())
        clock.advance(Duration.ofMinutes(11))

        close(orderNo).andExpect { status { isNoContent() } }

        assertThat(gateway.getPayment(orderNo)!!.status).isEqualTo(GatewayStatus.CANCELED)
        assertThat(paymentOf(orderNo).status).isEqualTo(PaymentStatus.CANCELED)
        assertThat(orderRepository.findByOrderNo(orderNo)!!.status).isEqualTo(OrderStatus.FAILED)
    }

    @Test
    fun `대행사 취소가 실패하면 503 PAY_005 이고 다시 정리할 수 있다`() {
        val orderNo = placeOrder()
        gateway.reset()
        gateway.amountOverride = 100
        gateway.cancelFailCount = 99
        confirm(orderNo)

        close(orderNo).andExpect {
            status { isServiceUnavailable() }
            jsonPath("$.code") { value("PAY_005") }
        }
        assertThat(orderRepository.findByOrderNo(orderNo)!!.status).isEqualTo(OrderStatus.PENDING)
        assertThat(instanceRepository.findByOrderNo(orderNo)!!.status).isEqualTo(SagaStatus.NEEDS_ATTENTION)

        gateway.cancelFailCount = 0
        close(orderNo).andExpect { status { isNoContent() } }

        assertThat(paymentOf(orderNo).status).isEqualTo(PaymentStatus.CANCELED)
        assertThat(orderRepository.findByOrderNo(orderNo)!!.status).isEqualTo(OrderStatus.FAILED)
    }

    @Test
    fun `다른 실행이 처리 중인 주문은 409 ORDER_006`() {
        val orderNo = placeOrder()
        gateway.nextResult = FakePaymentGateway.Outcome.TIMEOUT
        confirm(orderNo)
        clock.advance(Duration.ofMinutes(11))
        recorder.acquire(instanceRepository.findByOrderNo(orderNo)!!, "other-run")

        close(orderNo).andExpect {
            status { isConflict() }
            jsonPath("$.code") { value("ORDER_006") }
        }
        assertThat(orderRepository.findByOrderNo(orderNo)!!.status).isEqualTo(OrderStatus.PENDING)
    }

    @Test
    fun `확인 필요 목록에 없는 주문은 정리할 수 없다`() {
        val orderNo = placeOrder()
        gateway.nextResult = FakePaymentGateway.Outcome.TIMEOUT
        confirm(orderNo)

        // 결과를 모른 지 10분이 안 된 결제. 결과 확인 스케줄러가 아직 정하는 중
        close(orderNo).andExpect {
            status { isConflict() }
            jsonPath("$.code") { value("ORDER_003") }
        }
        assertThat(orderRepository.findByOrderNo(orderNo)!!.status).isEqualTo(OrderStatus.PENDING)
        assertThat(paymentOf(orderNo).status).isEqualTo(PaymentStatus.REQUESTED)
    }

    @Test
    fun `결제가 끝난 주문은 정리할 수 없다`() {
        val orderNo = placeOrder()
        confirm(orderNo)

        close(orderNo).andExpect {
            status { isConflict() }
            jsonPath("$.code") { value("ORDER_003") }
        }
        assertThat(orderRepository.findByOrderNo(orderNo)!!.status).isEqualTo(OrderStatus.PAID)
    }

    @Test
    fun `일반 회원은 정리할 수 없다`() {
        val orderNo = placeOrder()

        close(orderNo, userToken).andExpect { status { isForbidden() } }
    }

    @Test
    fun `회원이 취소한 주문의 멈춘 사가는 확인 필요 목록에 나오지 않는다`() {
        val orderNo = placeOrder()
        recorder.giveUp(recorder.startOrFind(orderNo))

        mockMvc.post("/api/orders/$orderNo/cancel") {
            header("Authorization", "Bearer $userToken")
        }.andExpect { status { isNoContent() } }

        mockMvc.get("/api/admin/attention") {
            header("Authorization", "Bearer $adminToken")
        }.andExpect { jsonPath("$.length()") { value(0) } }
    }
}
