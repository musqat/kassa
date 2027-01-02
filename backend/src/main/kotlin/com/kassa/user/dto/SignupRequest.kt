package com.kassa.user.dto

import jakarta.validation.constraints.Email
import jakarta.validation.constraints.NotBlank
import jakarta.validation.constraints.Pattern
import jakarta.validation.constraints.Size

// deleted_ 로 시작하는 아이디는 탈퇴한 회원 자리라 가입에 쓸 수 없다
const val LOGIN_ID_REGEX = "^(?!deleted_)[a-z0-9_]{4,20}$"
const val LOGIN_ID_MESSAGE = "4~20자, 영문 소문자·숫자·_ 만 쓸 수 있습니다"
// BCrypt 는 72바이트까지만 받는다. 한 글자가 1바이트인 문자만 허용
const val PASSWORD_REGEX = "^(?=.*[A-Za-z])(?=.*\\d)[ -~]{8,64}$"
const val PASSWORD_MESSAGE = "8~64자, 영문·숫자·기호만 쓰고 영문과 숫자를 모두 포함해야 합니다"

data class SignupRequest(
    @field:Pattern(regexp = LOGIN_ID_REGEX, message = LOGIN_ID_MESSAGE)
    val loginId: String,

    @field:NotBlank
    @field:Email
    @field:Size(max = 255)
    val email: String,

    @field:Pattern(regexp = PASSWORD_REGEX, message = PASSWORD_MESSAGE)
    val password: String,

    @field:NotBlank
    @field:Size(max = 50)
    val name: String,
) {
    // 비밀번호와 이름은 로그에 남기지 않음
    override fun toString() = "SignupRequest(loginId=$loginId, email=$email, password=***, name=***)"
}
