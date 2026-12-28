package com.kassa.payment.controller

import com.kassa.common.error.BusinessException
import com.kassa.common.error.ErrorCode
import com.kassa.common.security.userId
import com.kassa.order.repository.OrderRepository
import com.kassa.payment.dto.ConfirmPaymentRequest
import com.kassa.payment.dto.ConfirmPaymentResponse
import com.kassa.payment.gateway.GatewayException
import com.kassa.payment.gateway.GatewayTimeoutException
import com.kassa.saga.OrderSagaOrchestrator
import com.kassa.saga.SagaBusyException
import io.swagger.v3.oas.annotations.Operation
import io.swagger.v3.oas.annotations.security.SecurityRequirement
import io.swagger.v3.oas.annotations.tags.Tag
import jakarta.validation.Valid
import org.slf4j.LoggerFactory
import org.springframework.http.ResponseEntity
import org.springframework.security.core.annotation.AuthenticationPrincipal
import org.springframework.security.oauth2.jwt.Jwt
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RestController

private val log = LoggerFactory.getLogger(PaymentController::class.java)

@Tag(name = "결제")
@SecurityRequirement(name = "bearer-jwt")
@RestController
@RequestMapping("/api/payments")
class PaymentController(
    private val orchestrator: OrderSagaOrchestrator,
    private val orderRepository: OrderRepository,
) {

    @Operation(
        summary = "결제 승인",
        description = "대행사 승인을 걸고 주문을 확정한다. 응답이 없거나 같은 주문을 처리하는 중이면 202, 거절이면 409, 남의 주문번호는 404",
    )
    @PostMapping("/confirm")
    fun confirm(
        @AuthenticationPrincipal jwt: Jwt,
        @Valid @RequestBody request: ConfirmPaymentRequest,
    ): ResponseEntity<ConfirmPaymentResponse> {
        val userId = jwt.userId()

        val unknown = try {
            orchestrator.start(request.orderNo, userId, request.approvalToken)
            false
        } catch (e: GatewayTimeoutException) {
            // 승인 여부를 모르는 것이지 실패한 게 아니다. 확인 스케줄러가 결과를 정한다
            log.warn("승인 결과를 모른다: {}", request.orderNo, e)
            true
        } catch (e: SagaBusyException) {
            log.info("같은 주문을 처리하는 중: {}", request.orderNo)
            true
        } catch (e: GatewayException) {
            log.warn("대행사 거절: {} {}", request.orderNo, e.code)
            throw BusinessException(ErrorCode.PAYMENT_REJECTED)
        }

        // 주문 상태가 진실이다. 사가 기록이 아니라 orders 를 읽어 돌려준다
        val order = orderRepository.findByOrderNoAndUserId(request.orderNo, userId)
            ?: throw BusinessException(ErrorCode.ORDER_NOT_FOUND)

        val body = ConfirmPaymentResponse(order.orderNo, order.status)

        return if (unknown) ResponseEntity.accepted().body(body) else ResponseEntity.ok(body)
    }
}
