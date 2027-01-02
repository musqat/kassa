package com.kassa.order.domain

import com.kassa.common.crypto.PersonalDataCipher
import jakarta.persistence.Column
import jakarta.persistence.Convert
import jakarta.persistence.Entity
import jakarta.persistence.GeneratedValue
import jakarta.persistence.GenerationType
import jakarta.persistence.Id
import jakarta.persistence.Table
import java.time.Instant

// 회원의 기본 배송지. 회원당 하나
@Entity
@Table(name = "address")
class Address(
    userId: Long,
    shipping: ShippingInfo,
) {
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    var id: Long? = null
        protected set

    var userId: Long = userId
        protected set

    @Convert(converter = PersonalDataCipher::class)
    var receiver: String = shipping.receiver
        protected set

    @Column(name = "phone_enc")
    @Convert(converter = PersonalDataCipher::class)
    var phone: String = shipping.phone
        protected set

    @Convert(converter = PersonalDataCipher::class)
    var zipcode: String = shipping.zipcode
        protected set

    @Convert(converter = PersonalDataCipher::class)
    var addr1: String = shipping.addr1
        protected set

    @Convert(converter = PersonalDataCipher::class)
    var addr2: String? = shipping.addr2
        protected set

    @Column(insertable = false, updatable = false)
    var createdAt: Instant = Instant.now()
        protected set

    fun change(shipping: ShippingInfo) {
        receiver = shipping.receiver
        phone = shipping.phone
        zipcode = shipping.zipcode
        addr1 = shipping.addr1
        addr2 = shipping.addr2
    }
}
