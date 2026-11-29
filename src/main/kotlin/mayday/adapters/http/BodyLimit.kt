package mayday.adapters.http

import jakarta.servlet.FilterChain
import jakarta.servlet.ReadListener
import jakarta.servlet.ServletInputStream
import jakarta.servlet.http.HttpServletRequest
import jakarta.servlet.http.HttpServletRequestWrapper
import jakarta.servlet.http.HttpServletResponse
import mayday.MaydayProperties
import org.springframework.core.Ordered
import org.springframework.core.annotation.Order
import org.springframework.http.HttpStatus
import org.springframework.http.MediaType
import org.springframework.stereotype.Component
import org.springframework.web.filter.OncePerRequestFilter
import org.springframework.web.server.ResponseStatusException

/** Refuses request bodies over MAYDAY_MAX_BODY_SIZE with 413: by Content-Length, or while a chunked body is read. */
@Component
@Order(Ordered.HIGHEST_PRECEDENCE)
class BodyLimit(props: MaydayProperties) : OncePerRequestFilter() {
    private val max = props.maxBodySize.toBytes()

    override fun doFilterInternal(request: HttpServletRequest, response: HttpServletResponse, chain: FilterChain) {
        if (request.contentLengthLong > max) {
            response.status = HttpStatus.CONTENT_TOO_LARGE.value()
            response.contentType = MediaType.APPLICATION_JSON_VALUE
            response.writer.write(errorBody("invalid", "The request body is larger than $max bytes"))
            return
        }
        chain.doFilter(if (request.contentLengthLong < 0) Limited(request, max) else request, response)
    }

    private class Limited(request: HttpServletRequest, private val max: Long) : HttpServletRequestWrapper(request) {
        private val stream by lazy {
            val inner = request.inputStream
            object : ServletInputStream() {
                private var read = 0L
                override fun read(): Int = inner.read().also { if (it >= 0) count(1) }
                override fun read(b: ByteArray, off: Int, len: Int): Int = inner.read(b, off, len).also { if (it > 0) count(it.toLong()) }
                override fun isFinished() = inner.isFinished
                override fun isReady() = inner.isReady
                override fun setReadListener(listener: ReadListener) = inner.setReadListener(listener)
                private fun count(n: Long) {
                    read += n
                    if (read > max) throw ResponseStatusException(HttpStatus.CONTENT_TOO_LARGE, "The request body is larger than $max bytes")
                }
            }
        }

        override fun getInputStream(): ServletInputStream = stream
    }
}
