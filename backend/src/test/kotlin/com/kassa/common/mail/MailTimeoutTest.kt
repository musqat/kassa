package com.kassa.common.mail

import com.kassa.support.IntegrationTest
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.mail.javamail.JavaMailSenderImpl

class MailTimeoutTest : IntegrationTest() {

    @Autowired private lateinit var mailSender: JavaMailSenderImpl

    @Test
    fun `메일 서버 연결과 응답을 기다리는 시간에 상한이 있다`() {
        assertThat(mailSender.javaMailProperties)
            .containsKeys("mail.smtp.connectiontimeout", "mail.smtp.timeout", "mail.smtp.writetimeout")
    }
}
