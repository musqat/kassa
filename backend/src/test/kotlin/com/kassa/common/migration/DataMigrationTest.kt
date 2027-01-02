package com.kassa.common.migration

import com.kassa.common.crypto.PersonalDataCipher
import com.kassa.support.IntegrationTest
import org.assertj.core.api.Assertions.assertThat
import org.flywaydb.core.Flyway
import org.flywaydb.core.api.migration.JavaMigration
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.jdbc.core.JdbcTemplate
import javax.sql.DataSource

class DataMigrationTest : IntegrationTest() {

    @Autowired private lateinit var dataSource: DataSource
    @Autowired private lateinit var jdbcTemplate: JdbcTemplate
    @Autowired private lateinit var cipher: PersonalDataCipher
    @Autowired private lateinit var migrations: List<JavaMigration>

    // 평문으로 저장하던 때의 스키마에 회원 · 주문 · 배송지를 넣어 둠
    @BeforeEach
    fun setUp() {
        migrateTo("14")
        jdbcTemplate.update(
            "insert into $SCHEMA.users (login_id, email, password_hash, name) values ('hong01', 'a@example.com', '!', '홍길동')",
        )
        jdbcTemplate.update(
            """
            insert into $SCHEMA.orders (order_no, user_id, item_amount, shipping_fee, total_amount, status,
                                        receiver, phone_enc, zipcode, addr1, addr2)
            select 'ORDER-' || n, 1, 1000, 0, 1000, 'PAID', '받는이' || n, 'enc', '06236', '서울 강남구 ' || n, null
            from generate_series(1, $ORDERS) n
            """,
        )
        jdbcTemplate.update(
            """
            insert into $SCHEMA.address (user_id, receiver, phone_enc, zipcode, addr1, addr2, is_default)
            values (1, '홍길동', 'enc', '06236', ?, '10층', true)
            """,
            LONG_ADDRESS,
        )
        jdbcTemplate.update(
            "insert into $SCHEMA.webhook_inbox (event_id, payload, headers, status) values ('evt-1', '$PAYLOAD', '{}', 'DONE')",
        )
    }

    @AfterEach
    fun tearDown() {
        jdbcTemplate.execute("drop schema $SCHEMA cascade")
    }

    @Test
    fun `평문으로 저장된 배송지와 주문이 암호문으로 바뀐다`() {
        migrateTo("15")

        val orders = jdbcTemplate.queryForList("select id, receiver, zipcode, addr1, addr2, phone_enc from $SCHEMA.orders")
        assertThat(orders).hasSize(ORDERS).allSatisfy {
            assertThat(cipher.decrypt(it["receiver"] as String)).isEqualTo("받는이${it["id"]}")
            assertThat(cipher.decrypt(it["addr1"] as String)).isEqualTo("서울 강남구 ${it["id"]}")
            assertThat(cipher.decrypt(it["zipcode"] as String)).isEqualTo("06236")
            assertThat(it["addr2"]).isNull()
            assertThat(it["phone_enc"]).isEqualTo("enc")
        }

        val address = jdbcTemplate.queryForMap("select addr1, addr2 from $SCHEMA.address")
        assertThat(cipher.decrypt(address["addr1"] as String)).isEqualTo(LONG_ADDRESS)
        assertThat(cipher.decrypt(address["addr2"] as String)).isEqualTo("10층")
    }

    @Test
    fun `평문으로 저장된 회원 이름과 웹훅 본문이 암호문으로 바뀐다`() {
        migrateTo("16")

        val name = jdbcTemplate.queryForObject("select name from $SCHEMA.users", String::class.java)!!
        val payload = jdbcTemplate.queryForObject("select payload from $SCHEMA.webhook_inbox", String::class.java)!!
        assertThat(cipher.decrypt(name)).isEqualTo("홍길동")
        assertThat(cipher.decrypt(payload)).isEqualTo(PAYLOAD)
    }

    @Test
    fun `회원마다 지금 기본인 배송지 하나만 남는다`() {
        jdbcTemplate.update(
            """
            insert into $SCHEMA.users (login_id, email, password_hash, name, deleted_at)
            values ('deleted_2', 'deleted-2@invalid', '!', '탈퇴회원', now())
            """,
        )
        jdbcTemplate.update(
            """
            insert into $SCHEMA.address (user_id, receiver, phone_enc, zipcode, addr1, is_default)
            values (1, '옛 주소', 'enc', '06236', '서울', false),
                   (1, '지금 주소', 'enc', '06236', '부산', true),
                   (2, '탈퇴한 사람', 'enc', '06236', '대구', true)
            """,
        )

        migrateTo("17")

        val left = jdbcTemplate.queryForObject("select receiver from $SCHEMA.address", String::class.java)!!
        assertThat(cipher.decrypt(left)).isEqualTo("지금 주소")
    }

    @Test
    fun `탈퇴한 회원의 이메일만 이메일 형식이 아닌 값으로 바뀐다`() {
        jdbcTemplate.update(
            """
            insert into $SCHEMA.users (login_id, email, password_hash, name, deleted_at)
            values ('deleted_2', 'deleted-2@invalid', '!', '탈퇴회원', now())
            """,
        )

        migrateTo("18")

        val emails = jdbcTemplate.queryForList("select email from $SCHEMA.users order by id", String::class.java)
        assertThat(emails).containsExactly("a@example.com", "deleted_2")
    }

    private fun migrateTo(version: String) {
        Flyway.configure()
            .dataSource(dataSource)
            .schemas(SCHEMA)
            .javaMigrations(*migrations.toTypedArray())
            .target(version)
            .load()
            .migrate()
    }

    private companion object {
        const val SCHEMA = "data_migration"

        // 한 묶음(500)을 넘는 수
        const val ORDERS = 501
        val LONG_ADDRESS = "가".repeat(200)
        const val PAYLOAD = """{"data":{"orderId":"ORDER-1"}}"""
    }
}
