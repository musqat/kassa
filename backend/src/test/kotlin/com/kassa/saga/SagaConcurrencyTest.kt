package com.kassa.saga

import com.kassa.cart.repository.CartItemRepository
import com.kassa.catalog.domain.Category
import com.kassa.catalog.domain.Product
import com.kassa.catalog.repository.CategoryRepository
import com.kassa.catalog.repository.ProductRepository
import com.kassa.common.security.TokenIssuer
import com.kassa.order.domain.OrderStatus
import com.kassa.order.repository.OrderRepository
import com.kassa.payment.domain.PaymentStatus
import com.kassa.payment.gateway.FakePaymentGateway
import com.kassa.payment.repository.PaymentRepository
import com.kassa.saga.domain.SagaInstance
import com.kassa.saga.domain.SagaStatus
import com.kassa.saga.domain.StepStatus
import com.kassa.saga.repository.SagaInstanceRepository
import com.kassa.saga.repository.SagaStepRepository
import com.kassa.saga.step.ApprovePaymentStep
import com.kassa.support.IntegrationTest
import com.kassa.support.MutableClock
import com.kassa.support.MutableClockConfig
import com.kassa.support.awaitLockWait
import com.kassa.user.domain.Role
import com.kassa.user.domain.User
import com.kassa.user.repository.UserRepository
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc
import org.springframework.context.annotation.Import
import org.springframework.http.MediaType
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.security.crypto.password.PasswordEncoder
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.post
import org.springframework.transaction.support.TransactionTemplate
import java.time.Duration
import java.time.Instant
import java.util.concurrent.CountDownLatch
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

@AutoConfigureMockMvc
@Import(MutableClockConfig::class)
class SagaConcurrencyTest : IntegrationTest() {

    @Autowired
    private lateinit var mockMvc: MockMvc

    @Autowired
    private lateinit var orderRepository: OrderRepository

    @Autowired
    private lateinit var cartItemRepository: CartItemRepository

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
    private lateinit var stepRepository: SagaStepRepository

    @Autowired
    private lateinit var passwordEncoder: PasswordEncoder

    @Autowired
    private lateinit var tokenIssuer: TokenIssuer

    @Autowired
    private lateinit var gateway: FakePaymentGateway

    @Autowired
    private lateinit var clock: MutableClock

    @Autowired
    private lateinit var recorder: SagaRecorder

    @Autowired
    private lateinit var jdbcTemplate: JdbcTemplate

    @Autowired
    private lateinit var transactionTemplate: TransactionTemplate

    @Autowired
    private lateinit var recoveryService: SagaRecoveryService

    private lateinit var water: Product
    private lateinit var token: String
    private lateinit var pool: ExecutorService

    @BeforeEach
    fun setUp() {
        gateway.reset()
        clock.reset()
        pool = Executors.newFixedThreadPool(2)

        val category = categoryRepository.save(Category("음료"))
        water = productRepository.save(Product(category, "생수", 4_800, stock = 10))

        val user = userRepository.save(
            User("hong01", "a@example.com", passwordEncoder.encode("abcd1234")!!, "홍길동")
                .apply { verifyEmail(Instant.now()) },
        )
        token = tokenIssuer.issue(user.id!!, Role.USER, Instant.now()).value
    }

    @AfterEach
    fun tearDown() {
        gateway.reset()
        pool.shutdownNow()
    }

    private fun placeOrder(quantity: Int = 1): String {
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

    /** 승인 요청의 응답 코드 */
    private fun confirm(orderNo: String): Int =
        mockMvc.post("/api/payments/confirm") {
            header("Authorization", "Bearer $token")
            contentType = MediaType.APPLICATION_JSON
            content = """{"orderNo":"$orderNo"}"""
        }.andReturn().response.status

    /** 주문 · 결제 · 사가가 한 번 결제된 상태로 맞는지 확인 */
    private fun assertPaidOnce(orderNo: String) {
        val order = orderRepository.findByOrderNo(orderNo)!!
        assertThat(order.status).isEqualTo(OrderStatus.PAID)
        assertThat(paymentRepository.findAllByOrderIdOrderByIdDesc(order.id!!).map { it.status })
            .containsExactly(PaymentStatus.PAID)

        val instance = instanceRepository.findByOrderNo(orderNo)!!
        assertThat(instance.status).isEqualTo(SagaStatus.COMPLETED)

        val steps = stepRepository.findAllBySagaInstanceIdOrderByIdAsc(instance.id!!)
        assertThat(steps.map { it.stepName })
            .containsExactly(ApprovePaymentStep.NAME, "CONFIRM_ORDER")
        assertThat(steps.map { it.status }).containsOnly(StepStatus.DONE)
    }

    @Test
    fun `같은 주문을 처리하는 중에 다시 승인하면 202 이고 대행사를 다시 부르지 않는다`() {
        val orderNo = placeOrder()
        val hold = gateway.holdNextConfirm()

        val first = pool.submit<Int> { confirm(orderNo) }
        hold.awaitEntered()

        val second = confirm(orderNo)
        hold.release()

        assertThat(second).isEqualTo(202)
        assertThat(first.get(10, TimeUnit.SECONDS)).isEqualTo(200)

        assertPaidOnce(orderNo)
        val instance = instanceRepository.findByOrderNo(orderNo)!!
        val approve = stepRepository.findBySagaInstanceIdAndStepName(instance.id!!, ApprovePaymentStep.NAME)!!
        assertThat(approve.attemptCount).isEqualTo(1)
    }

    @Test
    fun `같은 주문에 승인이 동시에 와도 500 이 나지 않고 한 번만 결제된다`() {
        repeat(3) { round ->
            val orderNo = placeOrder()
            val gate = CountDownLatch(1)

            val responses = (1..2).map { pool.submit<Int> { gate.await(); confirm(orderNo) } }
            gate.countDown()
            val statuses = responses.map { it.get(10, TimeUnit.SECONDS) }

            assertThat(statuses).`as`("${round + 1}번째").containsAnyOf(200).allMatch { it == 200 || it == 202 }
            assertPaidOnce(orderNo)
        }

        val product = productRepository.findById(water.id!!).get()
        assertThat(product.stock).isEqualTo(7)
        assertThat(product.reservedStock).isEqualTo(0)
    }

    @Test
    fun `다른 실행이 사가를 만드는 중이면 기다렸다가 그 사가를 쓴다`() {
        val orderNo = placeOrder()

        val late = transactionTemplate.execute {
            instanceRepository.saveAndFlush(SagaInstance(SagaRecorder.SAGA_TYPE, orderNo))
            pool.submit<SagaInstance> { recorder.startOrFind(orderNo) }.also { jdbcTemplate.awaitLockWait() }
        }!!

        assertThat(late.get(10, TimeUnit.SECONDS).id).isEqualTo(instanceRepository.findByOrderNo(orderNo)!!.id)
    }

    @Test
    fun `임대 전에 읽은 사가를 저장해도 임대는 그대로다`() {
        val before = recorder.startOrFind(placeOrder())
        recorder.acquire(before, "first-run")

        instanceRepository.save(before.apply { touch(Instant.now(clock)) })

        assertThat(recorder.acquire(before, "second-run")).isNull()
    }

    @Test
    fun `임대 기한이 지나면 멈춘 실행 대신 다른 실행이 사가를 잇는다`() {
        val orderNo = placeOrder()
        // 임대를 잡은 채 멈춘 실행
        recorder.acquire(recorder.startOrFind(orderNo), "stopped-run")

        assertThat(confirm(orderNo)).isEqualTo(202)

        clock.advance(SagaRecorder.LEASE.plusSeconds(1))
        assertThat(confirm(orderNo)).isEqualTo(200)
        assertPaidOnce(orderNo)
    }

    @Test
    fun `임대를 잃은 실행은 다음 단계로 가지 않는다`() {
        val orderNo = placeOrder()
        val hold = gateway.holdNextConfirm()
        val first = pool.submit<Int> { confirm(orderNo) }
        hold.awaitEntered()

        // 기한이 지나 다른 실행이 임대를 가져감
        clock.advance(SagaRecorder.LEASE.plusSeconds(1))
        assertThat(confirm(orderNo)).isEqualTo(202)

        hold.release()
        assertThat(first.get(10, TimeUnit.SECONDS)).isEqualTo(202)

        val instance = instanceRepository.findByOrderNo(orderNo)!!
        assertThat(stepRepository.findBySagaInstanceIdAndStepName(instance.id!!, "CONFIRM_ORDER")).isNull()
        assertThat(orderRepository.findByOrderNo(orderNo)!!.status).isEqualTo(OrderStatus.PENDING)

        // 승인된 결제는 남아 있어서 복구가 주문까지 확정
        clock.advance(Duration.ofMinutes(11))
        recoveryService.recoverStuck(Duration.ofMinutes(10))
        assertPaidOnce(orderNo)
    }

    @Test
    fun `주문을 확정하는 사이 장바구니에서 그 상품을 지워도 결제가 완료된다`() {
        val orderNo = placeOrder()

        val paid = transactionTemplate.execute {
            cartItemRepository.deleteAllInBatch()
            pool.submit<Int> { confirm(orderNo) }.also { jdbcTemplate.awaitLockWait() }
        }!!

        assertThat(paid.get(10, TimeUnit.SECONDS)).isEqualTo(200)
        assertPaidOnce(orderNo)
    }
}
