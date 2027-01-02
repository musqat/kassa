package com.kassa.common.migration

import com.kassa.common.crypto.PersonalDataCipher
import org.springframework.stereotype.Component
import java.sql.Connection

// 평문으로 저장된 컬럼을 암호문으로 바꾸는 마이그레이션 도구
@Component
class ColumnEncryptor(
    private val cipher: PersonalDataCipher,
) {

    // 암호문은 평문보다 길어서 TEXT 로 넓힌 뒤 한 행씩 바꿈
    fun encrypt(connection: Connection, table: String, columns: List<String>) {
        connection.createStatement().use { statement ->
            statement.execute("ALTER TABLE $table " + columns.joinToString { "ALTER COLUMN $it TYPE TEXT" })
        }

        val select = "SELECT id, ${columns.joinToString()} FROM $table"
        val update = "UPDATE $table SET ${columns.joinToString { "$it = ?" }} WHERE id = ?"

        connection.createStatement().use { reader ->
            reader.fetchSize = BATCH
            val rows = reader.executeQuery(select)

            connection.prepareStatement(update).use { writer ->
                var waiting = 0
                while (rows.next()) {
                    columns.forEachIndexed { i, column ->
                        writer.setString(i + 1, rows.getString(column)?.let(cipher::encrypt))
                    }
                    writer.setLong(columns.size + 1, rows.getLong("id"))
                    writer.addBatch()

                    if (++waiting == BATCH) {
                        writer.executeBatch()
                        waiting = 0
                    }
                }
                writer.executeBatch()
            }
        }
    }

    private companion object {
        const val BATCH = 500
    }
}
