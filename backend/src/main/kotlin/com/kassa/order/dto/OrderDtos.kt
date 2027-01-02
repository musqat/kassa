package com.kassa.order.dto

import com.kassa.order.domain.ShippingInfo
import jakarta.validation.constraints.NotBlank
import jakarta.validation.constraints.Pattern
import jakarta.validation.constraints.Size

const val PHONE_REGEX = "^01[016-9]-?\\d{3,4}-?\\d{4}$"
const val ZIPCODE_REGEX = "^\\d{5}$"

data class PlaceOrderRequest(
    @field:NotBlank
    @field:Size(max = 50)
    val receiver: String,

    @field:Pattern(regexp = PHONE_REGEX, message = "휴대폰 번호 형식이 아닙니다")
    val phone: String,

    @field:Pattern(regexp = ZIPCODE_REGEX, message = "우편번호는 5자리 숫자입니다")
    val zipcode: String,

    @field:NotBlank
    @field:Size(max = 200)
    val addr1: String,

    @field:Size(max = 200)
    val addr2: String? = null,

    // 기본 배송지로도 저장
    val saveAddress: Boolean = false,
) {
    fun toShippingInfo() = ShippingInfo(receiver.trim(), phone, zipcode, addr1.trim(), addr2?.trim())

    // 받는 사람 · 전화번호 · 주소는 로그에 남기지 않음
    override fun toString() = "PlaceOrderRequest(saveAddress=$saveAddress)"
}

data class PlaceOrderResponse(
    val orderNo: String,
    val totalAmount: Long,
    // 금액 사전 등록에 실패하면 결제창을 열 수 없다
    val payable: Boolean = true,
)
