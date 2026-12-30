package com.kassa.common.web

import com.kassa.common.error.BusinessException
import com.kassa.common.error.ErrorCode
import jakarta.servlet.FilterChain
import jakarta.servlet.ReadListener
import jakarta.servlet.ServletInputStream
import jakarta.servlet.http.HttpServletRequest
import jakarta.servlet.http.HttpServletRequestWrapper
import jakarta.servlet.http.HttpServletResponse
import org.springframework.core.Ordered
import org.springframework.core.annotation.Order
import org.springframework.stereotype.Component
import org.springframework.web.filter.OncePerRequestFilter

// 본문을 MAX_BODY 바이트까지만 읽는다. 넘으면 413
@Component
@Order(Ordered.HIGHEST_PRECEDENCE + 2)
class BodyLimitFilter : OncePerRequestFilter() {

    override fun doFilterInternal(
        request: HttpServletRequest,
        response: HttpServletResponse,
        filterChain: FilterChain,
    ) {
        filterChain.doFilter(LimitedRequest(request), response)
    }

    private class LimitedRequest(request: HttpServletRequest) : HttpServletRequestWrapper(request) {
        private val limited by lazy { LimitedInputStream(request.inputStream) }

        override fun getInputStream(): ServletInputStream = limited
    }

    // 길이를 알리지 않은 본문도 세도록 읽은 만큼 더함
    private class LimitedInputStream(private val source: ServletInputStream) : ServletInputStream() {
        private var total = 0L

        override fun read(): Int = source.read().also { if (it >= 0) count(1) }

        override fun read(b: ByteArray, off: Int, len: Int): Int =
            source.read(b, off, len).also { if (it > 0) count(it) }

        private fun count(size: Int) {
            total += size
            if (total > MAX_BODY) throw BusinessException(ErrorCode.REQUEST_TOO_LARGE)
        }

        override fun isFinished(): Boolean = source.isFinished

        override fun isReady(): Boolean = source.isReady

        override fun setReadListener(listener: ReadListener) = source.setReadListener(listener)
    }

    companion object {
        const val MAX_BODY = 64 * 1024L
    }
}
