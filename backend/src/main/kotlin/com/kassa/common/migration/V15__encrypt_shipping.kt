package com.kassa.common.migration

import org.flywaydb.core.api.migration.BaseJavaMigration
import org.flywaydb.core.api.migration.Context
import org.springframework.stereotype.Component

// 저장된 배송지와 주문의 이름 · 주소를 암호문으로 바꿈
@Suppress("ClassName")
@Component
class V15__encrypt_shipping(
    private val encryptor: ColumnEncryptor,
) : BaseJavaMigration() {

    override fun migrate(context: Context) {
        val columns = listOf("receiver", "zipcode", "addr1", "addr2")

        encryptor.encrypt(context.connection, "address", columns)
        encryptor.encrypt(context.connection, "orders", columns)
    }
}
