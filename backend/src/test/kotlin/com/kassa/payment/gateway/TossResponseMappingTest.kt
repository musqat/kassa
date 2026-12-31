package com.kassa.payment.gateway

import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.hamcrest.Matchers.startsWith
import org.junit.jupiter.api.Test
import org.springframework.http.HttpStatus
import org.springframework.http.MediaType
import org.springframework.test.web.client.MockRestServiceServer
import org.springframework.test.web.client.match.MockRestRequestMatchers.queryParam
import org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo
import org.springframework.test.web.client.response.MockRestResponseCreators.withStatus
import org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess
import org.springframework.web.client.RestClient
import tools.jackson.databind.json.JsonMapper
import java.time.Instant

// 토스 응답을 흉내 내 구현체의 해석을 확인한다. 실제 토스는 부르지 않는다
class TossResponseMappingTest {

    private val builder: RestClient.Builder = RestClient.builder().baseUrl(BASE_URL)
    private val server: MockRestServiceServer = MockRestServiceServer.bindTo(builder).build()
    private val client: RestClient = builder.build()
    private val gateway = TossPaymentGateway(
        tossRestClient = client,
        transactionsClient = client,
        objectMapper = JsonMapper.builder().build(),
    )

    private fun lookupAnswers(status: HttpStatus, code: String) {
        server.expect(requestTo("$BASE_URL/v1/payments/orders/$ORDER_NO"))
            .andRespond(
                withStatus(status)
                    .contentType(MediaType.APPLICATION_JSON)
                    .body("""{"code":"$code","message":"토스 응답"}"""),
            )
    }

    private fun confirm() = gateway.confirmPayment(
        orderNo = ORDER_NO,
        amount = 12_600,
        idempotencyKey = "key-1",
        approvalToken = "payment-key-1",
    )

    private fun confirmAnswers(status: HttpStatus, code: String) {
        server.expect(requestTo("$BASE_URL/v1/payments/confirm"))
            .andRespond(
                withStatus(status)
                    .contentType(MediaType.APPLICATION_JSON)
                    .body("""{"code":"$code","message":"토스 응답"}"""),
            )
    }

    @Test
    fun `같은 멱등키 요청이 처리 중이라는 응답은 결과를 모르는 것으로 본다`() {
        confirmAnswers(HttpStatus.CONFLICT, "IDEMPOTENT_REQUEST_PROCESSING")

        assertThatThrownBy { confirm() }.isInstanceOf(GatewayTimeoutException::class.java)
    }

    @Test
    fun `토스 서버 오류는 결과를 모르는 것으로 본다`() {
        confirmAnswers(HttpStatus.INTERNAL_SERVER_ERROR, "FAILED_INTERNAL_SYSTEM_PROCESSING")

        assertThatThrownBy { confirm() }.isInstanceOf(GatewayTimeoutException::class.java)
    }

    @Test
    fun `JSON 이 아닌 서버 오류 응답도 결과를 모르는 것으로 본다`() {
        server.expect(requestTo("$BASE_URL/v1/payments/confirm"))
            .andRespond(
                withStatus(HttpStatus.BAD_GATEWAY)
                    .contentType(MediaType.TEXT_HTML)
                    .body("<html><body>502 Bad Gateway</body></html>"),
            )

        assertThatThrownBy { confirm() }.isInstanceOf(GatewayTimeoutException::class.java)
    }

    @Test
    fun `조회에 서버 오류가 오면 결과를 모르는 것으로 본다`() {
        lookupAnswers(HttpStatus.INTERNAL_SERVER_ERROR, "FAILED_INTERNAL_SYSTEM_PROCESSING")

        assertThatThrownBy { gateway.getPayment(ORDER_NO) }.isInstanceOf(GatewayTimeoutException::class.java)
    }

    @Test
    fun `조회에 없는 결제라는 답이 오면 결제가 없는 것으로 본다`() {
        lookupAnswers(HttpStatus.NOT_FOUND, "NOT_FOUND_PAYMENT")

        assertThat(gateway.getPayment(ORDER_NO)).isNull()
    }

    @Test
    fun `이미 처리된 결제라는 답 뒤 조회가 실패하면 결과를 모르는 것으로 본다`() {
        confirmAnswers(HttpStatus.BAD_REQUEST, "ALREADY_PROCESSED_PAYMENT")
        lookupAnswers(HttpStatus.INTERNAL_SERVER_ERROR, "FAILED_INTERNAL_SYSTEM_PROCESSING")

        assertThatThrownBy { confirm() }.isInstanceOf(GatewayTimeoutException::class.java)
    }

    @Test
    fun `카드사 거절은 거절로 확정한다`() {
        confirmAnswers(HttpStatus.FORBIDDEN, "REJECT_CARD_COMPANY")

        assertThatThrownBy { confirm() }
            .isInstanceOf(GatewayException::class.java)
            .hasFieldOrPropertyWithValue("code", "REJECT_CARD_COMPANY")
    }

    @Test
    fun `거래 조회는 한 번에 받는 건수를 채우면 다음 묶음을 이어서 읽는다`() {
        val firstPage = (1..TossPaymentGateway.TRANSACTIONS_PAGE).joinToString(",") { transaction(it) }
        server.expect(requestTo(startsWith("$BASE_URL/v1/transactions")))
            .andRespond(withSuccess("[$firstPage]", MediaType.APPLICATION_JSON))
        server.expect(requestTo(startsWith("$BASE_URL/v1/transactions")))
            .andExpect(queryParam("startingAfter", "tx-${TossPaymentGateway.TRANSACTIONS_PAGE}"))
            .andRespond(withSuccess("[${transaction(TossPaymentGateway.TRANSACTIONS_PAGE + 1)}]", MediaType.APPLICATION_JSON))

        val payments = gateway.findPayments(Instant.parse("2026-11-28T15:00:00Z"), Instant.parse("2026-11-29T15:00:00Z"))

        assertThat(payments).hasSize(TossPaymentGateway.TRANSACTIONS_PAGE + 1)
        server.verify()
    }

    private fun transaction(n: Int) =
        """{"paymentKey":"pay-$n","orderId":"order-$n","transactionKey":"tx-$n","method":"카드","status":"DONE","transactionAt":"2026-11-29T10:00:00+09:00","amount":1000}"""

    private companion object {
        const val BASE_URL = "https://api.tosspayments.com"
        const val ORDER_NO = "20261129-AAAAAAAA"
    }
}
