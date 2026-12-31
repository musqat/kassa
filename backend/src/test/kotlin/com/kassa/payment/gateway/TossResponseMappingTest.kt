package com.kassa.payment.gateway

import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import org.springframework.http.HttpStatus
import org.springframework.http.MediaType
import org.springframework.test.web.client.MockRestServiceServer
import org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo
import org.springframework.test.web.client.response.MockRestResponseCreators.withStatus
import org.springframework.web.client.RestClient
import tools.jackson.databind.json.JsonMapper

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

    private fun confirm() = gateway.confirmPayment(
        orderNo = "20261129-AAAAAAAA",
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
    fun `카드사 거절은 거절로 확정한다`() {
        confirmAnswers(HttpStatus.FORBIDDEN, "REJECT_CARD_COMPANY")

        assertThatThrownBy { confirm() }
            .isInstanceOf(GatewayException::class.java)
            .hasFieldOrPropertyWithValue("code", "REJECT_CARD_COMPANY")
    }

    private companion object {
        const val BASE_URL = "https://api.tosspayments.com"
    }
}
