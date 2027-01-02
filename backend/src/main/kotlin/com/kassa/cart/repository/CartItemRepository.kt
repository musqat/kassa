package com.kassa.cart.repository

import com.kassa.cart.domain.CartItem
import jakarta.persistence.LockModeType
import org.springframework.data.jpa.repository.EntityGraph
import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.Lock

interface CartItemRepository : JpaRepository<CartItem, Long> {

    // 항목마다 상품을 따로 읽지 않도록 한 번에 가져온다
    @EntityGraph(attributePaths = ["product"])
    fun findAllByUserIdOrderByIdDesc(userId: Long): List<CartItem>

    // 주문에서 쓴다. 상품을 미리 읽으면 잠금 조회가 옛 상태를 그대로 쓴다
    fun findAllByUserId(userId: Long): List<CartItem>

    // 수량을 바꾸기 전에 행을 잠그고 읽음. 남의 항목이거나 그사이 지워졌으면 null
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    fun findWithLockByIdAndUserId(id: Long, userId: Long): CartItem?

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    fun findWithLockByUserIdAndProductId(userId: Long, productId: Long): CartItem?

    // 삭제는 행을 잠그고 읽은 뒤 처리. 그사이 지워진 줄이 있어도 실패하지 않음
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    fun deleteByIdAndUserId(id: Long, userId: Long): Int

    // 상품을 지우면 담아 둔 항목도 같이 사라진다
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    fun deleteAllByProductId(productId: Long)

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    fun deleteAllByUserId(userId: Long)

    // 결제가 끝난 주문의 상품 줄만 삭제
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    fun deleteAllByUserIdAndProductIdIn(userId: Long, productIds: Collection<Long>)
}
