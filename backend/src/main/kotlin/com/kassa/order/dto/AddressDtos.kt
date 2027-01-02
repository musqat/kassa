package com.kassa.order.dto

import com.kassa.order.domain.Address
import com.kassa.order.domain.ShippingInfo
import jakarta.validation.constraints.NotBlank
import jakarta.validation.constraints.Pattern
import jakarta.validation.constraints.Size

data class AddressRequest(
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
) {
    fun toShippingInfo() = ShippingInfo(receiver.trim(), phone, zipcode, addr1.trim(), addr2?.trim())

    // 받는 사람 · 전화번호 · 주소는 로그에 남기지 않음
    override fun toString() = "AddressRequest(***)"
}

// 본인에게만 주는 값이라 전화번호를 가리지 않음
data class AddressResponse(
    val receiver: String,
    val phone: String,
    val zipcode: String,
    val addr1: String,
    val addr2: String?,
) {
    companion object {
        fun of(address: Address) = AddressResponse(
            receiver = address.receiver,
            phone = address.phone,
            zipcode = address.zipcode,
            addr1 = address.addr1,
            addr2 = address.addr2,
        )
    }

    override fun toString() = "AddressResponse(***)"
}
