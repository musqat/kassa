package com.kassa.common.migration

import org.flywaydb.core.api.migration.BaseJavaMigration
import org.flywaydb.core.api.migration.Context
import org.springframework.stereotype.Component

// 저장된 회원 이름과 웹훅 본문을 암호문으로 바꿈
@Suppress("ClassName")
@Component
class V16__encrypt_member_and_webhook(
    private val encryptor: ColumnEncryptor,
) : BaseJavaMigration() {

    override fun migrate(context: Context) {
        encryptor.encrypt(context.connection, "users", listOf("name"))
        encryptor.encrypt(context.connection, "webhook_inbox", listOf("payload"))
    }
}
