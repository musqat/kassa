package com.kassa.order.controller

import com.kassa.common.security.userId
import com.kassa.order.dto.AddressRequest
import com.kassa.order.dto.AddressResponse
import com.kassa.order.service.AddressService
import io.swagger.v3.oas.annotations.Operation
import io.swagger.v3.oas.annotations.security.SecurityRequirement
import io.swagger.v3.oas.annotations.tags.Tag
import jakarta.validation.Valid
import org.springframework.http.HttpStatus
import org.springframework.http.ResponseEntity
import org.springframework.security.core.annotation.AuthenticationPrincipal
import org.springframework.security.oauth2.jwt.Jwt
import org.springframework.web.bind.annotation.DeleteMapping
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PutMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.ResponseStatus
import org.springframework.web.bind.annotation.RestController

@Tag(name = "기본 배송지")
@SecurityRequirement(name = "bearer-jwt")
@RestController
@RequestMapping("/api/users/me/address")
class AddressController(
    private val addressService: AddressService,
) {

    @Operation(summary = "기본 배송지 조회", description = "저장한 배송지가 없으면 204")
    @GetMapping
    fun find(@AuthenticationPrincipal jwt: Jwt): ResponseEntity<AddressResponse> =
        addressService.find(jwt.userId())
            ?.let { ResponseEntity.ok(it) }
            ?: ResponseEntity.noContent().build()

    @Operation(summary = "기본 배송지 저장", description = "이미 있으면 새 값으로 바꾼다")
    @PutMapping
    @ResponseStatus(HttpStatus.NO_CONTENT)
    fun save(@AuthenticationPrincipal jwt: Jwt, @Valid @RequestBody request: AddressRequest) {
        addressService.save(jwt.userId(), request.toShippingInfo())
    }

    @Operation(summary = "기본 배송지 삭제")
    @DeleteMapping
    @ResponseStatus(HttpStatus.NO_CONTENT)
    fun delete(@AuthenticationPrincipal jwt: Jwt) {
        addressService.delete(jwt.userId())
    }
}
