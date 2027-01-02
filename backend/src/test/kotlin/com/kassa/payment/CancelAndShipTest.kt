package com.kassa.payment

import com.kassa.catalog.domain.Category
import com.kassa.catalog.domain.Product
import com.kassa.catalog.repository.CategoryRepository
import com.kassa.catalog.repository.ProductRepository
import com.kassa.common.security.TokenIssuer
import com.kassa.order.domain.OrderStatus
import com.kassa.order.repository.OrderRepository
import com.kassa.payment.domain.PaymentStatus
import com.kassa.payment.gateway.FakePaymentGateway
import com.kassa.payment.gateway.GatewayTimeoutException
import com.kassa.payment.repository.PaymentRepository
import com.kassa.payment.service.CancelOrderService
import com.kassa.payment.service.PaymentResultChecker
import com.kassa.support.IntegrationTest
import com.kassa.user.domain.Role
import com.kassa.user.domain.User
import com.kassa.user.repository.UserRepository
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.mockito.ArgumentMatchers.anyLong
import org.mockito.ArgumentMatchers.anyString
import org.mockito.Mockito.doAnswer
import org.mockito.Mockito.doCallRealMethod
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc
import org.springframework.http.MediaType
import org.springframework.security.crypto.password.PasswordEncoder
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.ResultActionsDsl
import org.springframework.test.web.servlet.patch
import org.springframework.test.web.servlet.post
import java.time.Duration
import java.time.Instant

// 회원의 결제 취소와 관리자의 배송 처리가 겹치는 경우
@AutoConfigureMockMvc
class CancelAndShipTest : IntegrationTest() {

    @Autowired private lateinit var mockMvc: MockMvc
    @Autowired private lateinit var orderRepository: OrderRepository
    @Autowired private lateinit var productRepository: ProductRepository
    @Autowired private lateinit var categoryRepository: CategoryRepository
    @Autowired private lateinit var userRepository: UserRepository
    @Autowired private lateinit var paymentRepository: PaymentRepository
    @Autowired private lateinit var passwordEncoder: PasswordEncoder
    @Autowired private lateinit var tokenIssuer: TokenIssuer
    @MockitoSpyBean private lateinit var gateway: FakePaymentGateway
    @Autowired private lateinit var checker: PaymentResultChecker
    @Autowired private lateinit var cancelOrderService: CancelOrderService

    private lateinit var water: Product
    private lateinit var token: String
    private lateinit var adminToken: String

    @BeforeEach
    fun setUp() {
        gateway.reset()

        val category = categoryRepository.save(Category("음료"))
        water = productRepository.save(Product(category, "생수", 4_800, stock = 10))

        token = tokenFor("hong01", "a@example.com", Role.USER)
        adminToken = tokenFor("admin01", "admin@example.com", Role.ADMIN)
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

    /** 담기부터 승인까지. 주문번호 리턴 */
    private fun paidOrder(): String {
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
        val orderNo = Regex("\"orderNo\":\"([^\"]+)\"").find(body)!!.groupValues[1]

        mockMvc.post("/api/payments/confirm") {
            header("Authorization", "Bearer $token")
            contentType = MediaType.APPLICATION_JSON
            content = """{"orderNo":"$orderNo"}"""
        }.andExpect { status { isOk() } }

        return orderNo
    }

    private fun cancel(orderNo: String): ResultActionsDsl =
        mockMvc.post("/api/orders/$orderNo/cancel") {
            header("Authorization", "Bearer $token")
        }

    private fun ship(orderNo: String): ResultActionsDsl =
        mockMvc.patch("/api/admin/orders/$orderNo/ship") {
            header("Authorization", "Bearer $adminToken")
        }

    private fun orderOf(orderNo: String) = orderRepository.findByOrderNo(orderNo)!!

    private fun paymentOf(orderNo: String) =
        paymentRepository.findAllByOrderIdOrderByIdDesc(orderOf(orderNo).id!!).single()

    @Test
    fun `취소가 대행사를 부르는 사이의 배송 처리는 409 ORDER_005 이고 주문은 취소된다`() {
        val orderNo = paidOrder()
        var shipStatus = 0
        doAnswer { call ->
            shipStatus = ship(orderNo).andReturn().response.status
            call.callRealMethod()
        }.`when`(gateway).cancelPayment(anyString(), anyLong(), anyString())

        cancel(orderNo).andExpect { status { isNoContent() } }

        assertThat(shipStatus).isEqualTo(409)
        assertThat(orderOf(orderNo).status).isEqualTo(OrderStatus.CANCELED)
        assertThat(paymentOf(orderNo).status).isEqualTo(PaymentStatus.CANCELED)
    }

    @Test
    fun `대행사 취소 결과를 모르는 주문은 배송 처리가 막히고 다시 취소하면 취소된다`() {
        val orderNo = paidOrder()
        // 대행사는 취소했는데 응답이 끊김
        doAnswer { call ->
            call.callRealMethod()
            throw GatewayTimeoutException("응답이 없습니다")
        }.`when`(gateway).cancelPayment(anyString(), anyLong(), anyString())

        cancel(orderNo).andExpect {
            status { isServiceUnavailable() }
            jsonPath("$.code") { value("PAY_005") }
        }
        ship(orderNo).andExpect {
            status { isConflict() }
            jsonPath("$.code") { value("ORDER_005") }
        }
        assertThat(orderOf(orderNo).status).isEqualTo(OrderStatus.PAID)

        doCallRealMethod().`when`(gateway).cancelPayment(anyString(), anyLong(), anyString())
        cancel(orderNo).andExpect { status { isNoContent() } }

        assertThat(orderOf(orderNo).status).isEqualTo(OrderStatus.CANCELED)
        assertThat(paymentOf(orderNo).status).isEqualTo(PaymentStatus.CANCELED)
        assertThat(productRepository.findById(water.id!!).get().stock).isEqualTo(10)
    }

    /** 대행사는 취소했는데 응답이 끊겨 주문이 결제 완료로 남은 상태 */
    private fun cancelWithLostResponse(): String {
        val orderNo = paidOrder()
        doAnswer { call ->
            call.callRealMethod()
            throw GatewayTimeoutException("응답이 없습니다")
        }.`when`(gateway).cancelPayment(anyString(), anyLong(), anyString())
        cancel(orderNo).andExpect { status { isServiceUnavailable() } }
        doCallRealMethod().`when`(gateway).cancelPayment(anyString(), anyLong(), anyString())

        return orderNo
    }

    @Test
    fun `응답이 끊긴 취소는 스케줄러가 같은 키로 다시 걸어 주문을 취소로 닫는다`() {
        val orderNo = cancelWithLostResponse()
        val key = paymentOf(orderNo).cancelIdempotencyKey

        val finished = checker.finishCancels(Duration.ZERO)

        assertThat(finished).isEqualTo(1)
        assertThat(orderOf(orderNo).status).isEqualTo(OrderStatus.CANCELED)
        assertThat(paymentOf(orderNo).status).isEqualTo(PaymentStatus.CANCELED)
        assertThat(paymentOf(orderNo).cancelIdempotencyKey).isEqualTo(key)
        assertThat(productRepository.findById(water.id!!).get().stock).isEqualTo(10)
    }

    @Test
    fun `방금 시작한 취소와 취소를 시작하지 않은 주문은 스케줄러가 건드리지 않는다`() {
        val canceling = cancelWithLostResponse()
        val paid = paidOrder()

        assertThat(checker.finishCancels(Duration.ofMinutes(3))).isEqualTo(0)
        assertThat(orderOf(canceling).status).isEqualTo(OrderStatus.PAID)

        assertThat(checker.finishCancels(Duration.ZERO)).isEqualTo(1)
        assertThat(orderOf(paid).status).isEqualTo(OrderStatus.PAID)
    }

    @Test
    fun `배송 처리된 주문의 취소는 대행사를 부르기 전에 409 ORDER_003 이다`() {
        val orderNo = paidOrder()
        ship(orderNo).andExpect { status { isOk() } }

        cancel(orderNo).andExpect {
            status { isConflict() }
            jsonPath("$.code") { value("ORDER_003") }
        }

        assertThat(orderOf(orderNo).status).isEqualTo(OrderStatus.SHIPPED)
        assertThat(paymentOf(orderNo).status).isEqualTo(PaymentStatus.PAID)
    }

    /** 결제는 취소했는데 주문을 닫기 전에 서버가 멈춘 상태 */
    private fun refundedButNotClosed(): String {
        val orderNo = paidOrder()
        cancelOrderService.refund(orderOf(orderNo).id!!, orderNo)

        return orderNo
    }

    @Test
    fun `결제가 취소되고 아직 닫히지 않은 주문은 배송 처리가 409 ORDER_005`() {
        val orderNo = refundedButNotClosed()

        ship(orderNo).andExpect {
            status { isConflict() }
            jsonPath("$.code") { value("ORDER_005") }
        }

        assertThat(orderOf(orderNo).status).isEqualTo(OrderStatus.PAID)
    }

    @Test
    fun `결제가 취소되고 닫히지 않은 주문은 스케줄러가 취소로 닫고 재고를 되돌린다`() {
        val orderNo = refundedButNotClosed()

        assertThat(checker.finishCancels(Duration.ZERO)).isEqualTo(1)

        assertThat(orderOf(orderNo).status).isEqualTo(OrderStatus.CANCELED)
        assertThat(productRepository.findById(water.id!!).get().stock).isEqualTo(10)
    }
}
