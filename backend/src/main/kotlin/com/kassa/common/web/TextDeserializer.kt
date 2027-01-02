package com.kassa.common.web

import org.springframework.boot.jackson.JacksonComponent
import tools.jackson.core.JsonParser
import tools.jackson.databind.DeserializationContext
import tools.jackson.databind.deser.jdk.StringDeserializer

// 본문의 문자열 읽기. PostgreSQL 에 저장할 수 없는 NUL 문자가 있으면 거절
@JacksonComponent
class TextDeserializer : StringDeserializer() {

    override fun deserialize(parser: JsonParser, context: DeserializationContext): String? {
        val text = super.deserialize(parser, context)
        if (text != null && '\u0000' in text) {
            context.reportInputMismatch<Unit>(this, "NUL 문자가 있는 문자열")
        }

        return text
    }
}
