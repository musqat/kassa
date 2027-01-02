package com.kassa.order.dto

import com.kassa.common.crypto.maskPhone
import com.kassa.order.domain.Order
import com.kassa.order.domain.OrderStatus
import java.time.Instant

data class OrderItemResponse(
    val productId: Long,
    val name: String,
    val price: Long,
    val quantity: Int,
    val lineAmount: Long,
)

data class OrderResponse(
    val orderNo: String,
    val status: OrderStatus,
    val itemAmount: Long,
    val shippingFee: Long,
    val totalAmount: Long,
    val items: List<OrderItemResponse>,
    val receiver: String,
    val phone: String,
    val zipcode: String,
    val addr1: String,
    val addr2: String?,
    val createdAt: Instant,
    val paidAt: Instant?,
    // 결제 수단은 Payment 에 있다. 목록에서는 읽지 않아 null 이다
    val method: String?,
    // 승인 결과를 모르는 중. 상세에서만 채운다
    val paymentInProgress: Boolean = false,
) {
    companion object {
        fun of(order: Order, method: String? = null, paymentInProgress: Boolean = false) = OrderResponse(
            orderNo = order.orderNo,
            status = order.status,
            itemAmount = order.itemAmount,
            shippingFee = order.shippingFee,
            totalAmount = order.totalAmount,
            items = order.items.map {
                OrderItemResponse(it.productId, it.productName, it.price, it.quantity, it.lineAmount)
            },
            receiver = order.receiver,
            phone = maskPhone(order.phone),
            zipcode = order.zipcode,
            addr1 = order.addr1,
            addr2 = order.addr2,
            createdAt = order.createdAt,
            paidAt = order.paidAt,
            method = method,
            paymentInProgress = paymentInProgress,
        )
    }
}
