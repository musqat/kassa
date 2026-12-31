package com.kassa.payment

import com.kassa.catalog.domain.Category
import com.kassa.catalog.domain.Product
import com.kassa.catalog.repository.CategoryRepository
import com.kassa.catalog.repository.ProductRepository
import com.kassa.common.security.TokenIssuer
import com.kassa.order.domain.Order
import com.kassa.order.domain.OrderStatus
import com.kassa.order.repository.OrderRepository
import com.kassa.order.service.OrderService
import com.kassa.payment.domain.PaymentStatus
import com.kassa.payment.gateway.FakePaymentGateway
import com.kassa.payment.gateway.GatewayStatus
import com.kassa.payment.repository.PaymentRepository
import com.kassa.payment.service.PaymentResultChecker
import com.kassa.payment.service.PaymentResultRecorder
import com.kassa.saga.SagaRecorder
import com.kassa.saga.SagaRecoveryService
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
import org.springframework.test.web.servlet.get
import org.springframework.test.web.servlet.post
import java.time.Duration
import java.time.Instant

@AutoConfigureMockMvc
@Import(MutableClockConfig::class)
class PaymentResultCheckerTest : IntegrationTest() {

    @Autowired
    private lateinit var mockMvc: MockMvc

    @Autowired
    private lateinit var orderRepository: OrderRepository

    @Autowired
    private lateinit var productRepository: ProductRepository

    @Autowired
    private lateinit var categoryRepository: CategoryRepository

    @Autowired
    private lateinit var userRepository: UserRepository

    @Autowired
    private lateinit var paymentRepository: PaymentRepository

    @Autowired
    private lateinit var instanceRepository: SagaInstanceRepository

    @Autowired
    private lateinit var passwordEncoder: PasswordEncoder

    @Autowired
    private lateinit var tokenIssuer: TokenIssuer

    @Autowired
    private lateinit var gateway: FakePaymentGateway

    @Autowired
    private lateinit var checker: PaymentResultChecker

    @Autowired
    private lateinit var resultRecorder: PaymentResultRecorder

    @Autowired
    private lateinit var recoveryService: SagaRecoveryService

    @Autowired
    private lateinit var clock: MutableClock

    @Autowired
    private lateinit var sagaRecorder: SagaRecorder

    @Autowired
    private lateinit var orderService: OrderService

    private val staleAfter: Duration = Duration.ofMinutes(3)

    private lateinit var water: Product
    private lateinit var token: String
    private var userId: Long = 0

    @BeforeEach
    fun setUp() {
        gateway.reset()
        clock.reset()

        val category = categoryRepository.save(Category("음료"))
        water = productRepository.save(Product(category, "생수", 4_800, stock = 10))

        val user = userRepository.save(
            User("hong01", "a@example.com", passwordEncoder.encode("abcd1234")!!, "홍길동")
                .apply { verifyEmail(Instant.now()) },
        )
        userId = user.id!!
        token = tokenIssuer.issue(userId, Role.USER, Instant.now()).value
    }

    private fun placeOrder(quantity: Int = 2): String {
        mockMvc.post("/api/cart/items") {
            header("Authorization", "Bearer $token")
            contentType = MediaType.APPLICATION_JSON
            content = """{"productId":${water.id},"quantity":$quantity}"""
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

    // 승인 호출이 타임아웃으로 끝난 상태를 만든다. 대행사에는 결제가 남지 않는다
    private fun timeoutOnConfirm(orderNo: String) {
        gateway.nextResult = FakePaymentGateway.Outcome.TIMEOUT
        confirm(orderNo)
        gateway.nextResult = FakePaymentGateway.Outcome.SUCCESS
    }

    private fun paymentOf(orderNo: String) =
        paymentRepository.findAllByOrderIdOrderByIdDesc(orderRepository.findByOrderNo(orderNo)!!.id!!).first()

    @Test
    fun `타임아웃이면 결제가 REQUESTED 로 남고 사가는 RUNNING 이다`() {
        val orderNo = placeOrder()

        timeoutOnConfirm(orderNo)

        assertThat(paymentOf(orderNo).status).isEqualTo(PaymentStatus.REQUESTED)
        assertThat(instanceRepository.findByOrderNo(orderNo)!!.status).isEqualTo(SagaStatus.RUNNING)
        assertThat(orderRepository.findByOrderNo(orderNo)!!.status).isEqualTo(OrderStatus.PENDING)
    }

    @Test
    fun `대행사에 승인 기록이 없으면 FAILED 로 확정된다`() {
        val orderNo = placeOrder()
        timeoutOnConfirm(orderNo)
        clock.advance(Duration.ofMinutes(4))
        val count = checker.checkStale(staleAfter)

        assertThat(count).isEqualTo(1)
        assertThat(paymentOf(orderNo).status).isEqualTo(PaymentStatus.FAILED)
    }

    @Test
    fun `대행사에 승인이 있으면 PAID 로 확정된다`() {
        val orderNo = placeOrder()
        timeoutOnConfirm(orderNo)
        gateway.plant(orderNo, 12_600, Instant.now())
        clock.advance(Duration.ofMinutes(4))
        checker.checkStale(staleAfter)
        assertThat(paymentOf(orderNo).status).isEqualTo(PaymentStatus.PAID)
        assertThat(paymentOf(orderNo).transactionId).isNotNull
    }

    @Test
    fun `3분이 지나지 않은 결제는 가져가지 않는다`() {
        val orderNo = placeOrder()
        timeoutOnConfirm(orderNo)
        checker.checkStale(staleAfter)

        val count = checker.checkStale(staleAfter)

        assertThat(count).isEqualTo(0)
        assertThat(paymentOf(orderNo).status).isEqualTo(PaymentStatus.REQUESTED)
    }

    @Test
    fun `확정된 뒤 복구가 주문까지 끝낸다`() {
        val orderNo = placeOrder()
        timeoutOnConfirm(orderNo)
        gateway.plant(orderNo, 12_600, Instant.now())
        clock.advance(Duration.ofMinutes(11))

        checker.checkStale(staleAfter)
        recoveryService.recoverStuck(Duration.ofMinutes(10))

        assertThat(orderRepository.findByOrderNo(orderNo)!!.status).isEqualTo(OrderStatus.PAID)
        assertThat(instanceRepository.findByOrderNo(orderNo)!!.status).isEqualTo(SagaStatus.COMPLETED)
        assertThat(paymentRepository.count()).isEqualTo(1)
    }

    @Test
    fun `다른 금액으로 승인된 결제를 확정하면 복구가 취소하고 주문을 닫는다`() {
        val orderNo = placeOrder()
        timeoutOnConfirm(orderNo)
        gateway.plant(orderNo, 100, Instant.now())
        clock.advance(Duration.ofMinutes(11))

        checker.checkStale(staleAfter)
        recoveryService.recoverStuck(Duration.ofMinutes(10))

        assertThat(orderRepository.findByOrderNo(orderNo)!!.status).isEqualTo(OrderStatus.FAILED)
        assertThat(instanceRepository.findByOrderNo(orderNo)!!.status).isEqualTo(SagaStatus.FAILED)
        assertThat(paymentOf(orderNo).status).isEqualTo(PaymentStatus.CANCELED)
        assertThat(gateway.getPayment(orderNo)!!.status).isEqualTo(GatewayStatus.CANCELED)
    }

    @Test
    fun `승인이 확정됐는데 주문은 결제 전이면 취소를 막고 결제 확인 중으로 보인다`() {
        val orderNo = placeOrder()
        timeoutOnConfirm(orderNo)
        gateway.plant(orderNo, 12_600, Instant.now())
        clock.advance(Duration.ofMinutes(4))
        checker.checkStale(staleAfter)

        mockMvc.post("/api/orders/$orderNo/cancel") {
            header("Authorization", "Bearer $token")
        }.andExpect {
            status { isConflict() }
            jsonPath("$.code") { value("ORDER_006") }
        }

        mockMvc.get("/api/orders/$orderNo") {
            header("Authorization", "Bearer $token")
        }.andExpect {
            jsonPath("$.status") { value("PENDING") }
            jsonPath("$.paymentInProgress") { value(true) }
        }
    }

    @Test
    fun `승인 기록이 없다고 정해진 뒤 복구는 승인을 새로 걸지 않고 주문을 닫는다`() {
        val orderNo = placeOrder()
        timeoutOnConfirm(orderNo)
        clock.advance(Duration.ofMinutes(11))
        checker.checkStale(staleAfter)

        recoveryService.recoverStuck(Duration.ofMinutes(10))

        assertThat(gateway.confirmCalls.get()).isEqualTo(1)
        assertThat(orderRepository.findByOrderNo(orderNo)!!.status).isEqualTo(OrderStatus.FAILED)
        assertThat(instanceRepository.findByOrderNo(orderNo)!!.status).isEqualTo(SagaStatus.FAILED)
        assertThat(paymentRepository.count()).isEqualTo(1)
    }

    @Test
    fun `결제 기록이 실패로 정해진 뒤 대행사에 승인이 있으면 복구가 그 결제로 주문을 확정한다`() {
        val orderNo = placeOrder()
        timeoutOnConfirm(orderNo)
        clock.advance(Duration.ofMinutes(4))
        checker.checkStale(staleAfter)
        gateway.plant(orderNo, 12_600, Instant.now())
        clock.advance(Duration.ofMinutes(11))

        recoveryService.recoverStuck(Duration.ofMinutes(10))

        assertThat(gateway.confirmCalls.get()).isEqualTo(1)
        val order = orderRepository.findByOrderNo(orderNo)!!
        assertThat(order.status).isEqualTo(OrderStatus.PAID)
        assertThat(paymentRepository.findAllByOrderIdOrderByIdDesc(order.id!!).map { it.status })
            .containsExactly(PaymentStatus.PAID, PaymentStatus.FAILED)
    }

    @Test
    fun `회원이 여러 번 다시 시도한 결제도 승인이 확인되면 복구가 주문을 확정한다`() {
        val orderNo = placeOrder()
        gateway.nextResult = FakePaymentGateway.Outcome.TIMEOUT
        repeat(SagaRecoveryService.MAX_ATTEMPTS) { confirm(orderNo) }
        gateway.nextResult = FakePaymentGateway.Outcome.SUCCESS
        gateway.plant(orderNo, 12_600, Instant.now())
        clock.advance(Duration.ofMinutes(11))

        checker.checkStale(staleAfter)
        recoveryService.recoverStuck(Duration.ofMinutes(10))

        assertThat(orderRepository.findByOrderNo(orderNo)!!.status).isEqualTo(OrderStatus.PAID)
        assertThat(instanceRepository.findByOrderNo(orderNo)!!.status).isEqualTo(SagaStatus.COMPLETED)
    }

    /** 주문은 닫혔는데 결제는 결과를 모르는 채 남은 상태 */
    private fun closedWithUnknownPayment(): String {
        val orderNo = placeOrder()
        timeoutOnConfirm(orderNo)
        sagaRecorder.abandon(instanceRepository.findByOrderNo(orderNo)!!)
        orderService.closeFailed(orderNo)
        gateway.plant(orderNo, 12_600, Instant.now())
        clock.advance(Duration.ofMinutes(4))

        return orderNo
    }

    @Test
    fun `닫힌 주문에 승인이 확정된 결제는 대행사에서 취소한다`() {
        val orderNo = closedWithUnknownPayment()
        checker.checkStale(staleAfter)
        assertThat(paymentOf(orderNo).status).isEqualTo(PaymentStatus.PAID)

        val refunded = checker.refundClosed()

        assertThat(refunded).isEqualTo(1)
        assertThat(paymentOf(orderNo).status).isEqualTo(PaymentStatus.CANCELED)
        assertThat(gateway.getPayment(orderNo)!!.status).isEqualTo(GatewayStatus.CANCELED)
    }

    @Test
    fun `닫힌 주문의 결제 취소가 실패하면 다음 주기에 다시 취소한다`() {
        val orderNo = closedWithUnknownPayment()
        checker.checkStale(staleAfter)
        gateway.cancelFailCount = 1

        assertThat(checker.refundClosed()).isEqualTo(0)
        assertThat(paymentOf(orderNo).status).isEqualTo(PaymentStatus.PAID)

        assertThat(checker.refundClosed()).isEqualTo(1)
        assertThat(paymentOf(orderNo).status).isEqualTo(PaymentStatus.CANCELED)
    }

    @Test
    fun `결제 완료된 주문의 결제는 취소하지 않는다`() {
        val orderNo = placeOrder()
        confirm(orderNo)

        assertThat(checker.refundClosed()).isEqualTo(0)
        assertThat(paymentOf(orderNo).status).isEqualTo(PaymentStatus.PAID)
    }

    @Test
    fun `결과를 모르는 승인은 복구가 다시 걸지 않고 대행사에 물어 확정한다`() {
        val orderNo = placeOrder()
        timeoutOnConfirm(orderNo)
        gateway.plant(orderNo, 12_600, Instant.now())
        clock.advance(Duration.ofMinutes(11))

        recoveryService.recoverStuck(Duration.ofMinutes(10))

        assertThat(gateway.confirmCalls.get()).isEqualTo(1)
        assertThat(orderRepository.findByOrderNo(orderNo)!!.status).isEqualTo(OrderStatus.PAID)
        assertThat(paymentOf(orderNo).status).isEqualTo(PaymentStatus.PAID)
        assertThat(paymentRepository.count()).isEqualTo(1)
    }

    @Test
    fun `대행사에 승인 기록이 없으면 복구는 결과 확인을 기다린다`() {
        val orderNo = placeOrder()
        timeoutOnConfirm(orderNo)
        clock.advance(Duration.ofMinutes(11))

        recoveryService.recoverStuck(Duration.ofMinutes(10))

        assertThat(gateway.confirmCalls.get()).isEqualTo(1)
        assertThat(paymentOf(orderNo).status).isEqualTo(PaymentStatus.REQUESTED)
        assertThat(instanceRepository.findByOrderNo(orderNo)!!.status).isEqualTo(SagaStatus.RUNNING)
    }

    @Test
    fun `대행사에 묻는 사이 다른 실행이 승인으로 정한 결제는 실패로 덮어쓰지 않는다`() {
        val orderNo = placeOrder()
        timeoutOnConfirm(orderNo)
        // 결과 확인이 가져간 사본
        val stale = paymentOf(orderNo)

        gateway.plant(orderNo, 12_600, Instant.now())
        clock.advance(Duration.ofMinutes(11))
        recoveryService.recoverStuck(Duration.ofMinutes(10))
        assertThat(paymentOf(orderNo).status).isEqualTo(PaymentStatus.PAID)

        resultRecorder.fail(stale, "대행사에 승인 기록 없음")

        assertThat(paymentOf(orderNo).status).isEqualTo(PaymentStatus.PAID)
    }

    @Test
    fun `결과 확인이 정한 결제의 승인 시각은 대행사가 승인한 시각이다`() {
        val orderNo = placeOrder()
        timeoutOnConfirm(orderNo)
        val approvedAt = clock.instant()
        gateway.plant(orderNo, 12_600, approvedAt)
        clock.advance(Duration.ofDays(1))

        checker.checkStale(staleAfter)

        assertThat(paymentOf(orderNo).approvedAt).isEqualTo(approvedAt)
    }
}
