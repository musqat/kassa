package com.kassa.order.service

import com.kassa.common.error.BusinessException
import com.kassa.common.error.ErrorCode
import com.kassa.order.domain.Address
import com.kassa.order.domain.ShippingInfo
import com.kassa.order.dto.AddressResponse
import com.kassa.order.repository.AddressRepository
import com.kassa.user.repository.UserRepository
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional

// 회원의 기본 배송지 관리
@Service
class AddressService(
    private val addressRepository: AddressRepository,
    private val userRepository: UserRepository,
) {

    @Transactional(readOnly = true)
    fun find(userId: Long): AddressResponse? =
        addressRepository.findByUserId(userId)?.let(AddressResponse::of)

    @Transactional
    fun save(userId: Long, shipping: ShippingInfo) {
        lockMember(userId)

        val saved = addressRepository.findByUserId(userId)
        if (saved == null) {
            addressRepository.save(Address(userId, shipping))
        } else {
            saved.change(shipping)
        }
    }

    @Transactional
    fun delete(userId: Long) {
        lockMember(userId)
        addressRepository.deleteAllByUserId(userId)
    }

    // 같은 회원의 저장 · 삭제 · 탈퇴를 차례로 처리
    private fun lockMember(userId: Long) {
        val user = userRepository.findForUpdate(userId)
        if (user == null || user.deletedAt != null) throw BusinessException(ErrorCode.UNAUTHORIZED)
    }
}
