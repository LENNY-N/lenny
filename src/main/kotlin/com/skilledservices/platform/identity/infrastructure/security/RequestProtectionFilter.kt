package com.skilledservices.platform.identity.infrastructure.security

import jakarta.servlet.FilterChain
import jakarta.servlet.ReadListener
import jakarta.servlet.ServletInputStream
import jakarta.servlet.http.HttpServletRequest
import jakarta.servlet.http.HttpServletRequestWrapper
import jakarta.servlet.http.HttpServletResponse
import org.springframework.http.HttpStatus
import org.springframework.http.MediaType
import org.springframework.stereotype.Component
import org.springframework.web.filter.OncePerRequestFilter
import tools.jackson.databind.ObjectMapper
import java.io.BufferedReader
import java.io.ByteArrayInputStream
import java.io.InputStreamReader
import com.skilledservices.platform.shared.web.CLIENT_ADDRESS_ATTRIBUTE

@Component
class RequestProtectionFilter(
    private val properties: RequestProtectionProperties,
    private val limiter: AuthenticationRequestLimiter,
    private val json: ObjectMapper,
) : OncePerRequestFilter() {
    private val addresses = ClientAddressResolver(properties.trustedProxyCidrs)
    override fun doFilterInternal(request: HttpServletRequest, response: HttpServletResponse, chain: FilterChain) {
        val path = request.requestURI.removePrefix(request.contextPath)
        if (!path.startsWith("/api/v1/") || request.method == "OPTIONS") { chain.doFilter(request, response); return }
        val clientAddress = addresses.resolve(request)
        request.setAttribute(CLIENT_ADDRESS_ATTRIBUTE, clientAddress)
        if (request.method == "POST" && path.startsWith("/api/v1/auth/") && path != "/api/v1/auth/logout") {
            val (group, limit) = when {
                path.startsWith("/api/v1/auth/register/") -> "register" to properties.registrationLimit
                path == "/api/v1/auth/login" || path == "/api/v1/auth/login/phone" || path == "/api/v1/auth/google" -> "login" to properties.loginLimit
                path == "/api/v1/auth/refresh" -> "refresh" to properties.refreshLimit
                path.startsWith("/api/v1/auth/phone/") || path.startsWith("/api/v1/auth/email/") || path.startsWith("/api/v1/auth/password/") -> "recovery" to properties.recoveryLimit
                else -> "other" to properties.refreshLimit
            }
            // The servlet address is populated by the configured proxy integration, never by User-Agent.
            val allowance = limiter.consume(group, clientAddress, limit)
            if (!allowance.allowed) {
                response.setHeader("Retry-After", allowance.retryAfterSeconds.toString())
                writeProblem(request, response, HttpStatus.TOO_MANY_REQUESTS, "security.rate_limited", "Too many requests. Please try again shortly.", json)
                return
            }
        }
        val type = request.contentType?.let { runCatching { MediaType.parseMediaType(it) }.getOrNull() }
        val isJson = type?.subtype?.lowercase()?.let { it == "json" || it.endsWith("+json") } == true
        if (!isJson || request.method !in setOf("POST", "PUT", "PATCH", "DELETE")) { chain.doFilter(request, response); return }
        if (request.contentLengthLong > properties.maxJsonBodyBytes) { tooLarge(request, response); return }
        // A length header is optional: enforce the same cap for chunked requests before JSON binding.
        val content = request.inputStream.readNBytes(properties.maxJsonBodyBytes + 1)
        if (content.size > properties.maxJsonBodyBytes) { tooLarge(request, response); return }
        chain.doFilter(JsonBodyRequest(request, content), response)
    }

    private fun tooLarge(request: HttpServletRequest, response: HttpServletResponse) =
        writeProblem(request, response, HttpStatus.PAYLOAD_TOO_LARGE, "request.body_too_large", "The JSON request body exceeds the configured limit.", json)
}

private class JsonBodyRequest(request: HttpServletRequest, private val content: ByteArray) : HttpServletRequestWrapper(request) {
    override fun getContentLength() = content.size
    override fun getContentLengthLong() = content.size.toLong()
    override fun getInputStream(): ServletInputStream = object : ServletInputStream() {
        private val source = ByteArrayInputStream(content)
        override fun read() = source.read()
        override fun read(buffer: ByteArray, offset: Int, length: Int) = source.read(buffer, offset, length)
        override fun isFinished() = source.available() == 0
        override fun isReady() = true
        override fun setReadListener(listener: ReadListener) { throw UnsupportedOperationException("Synchronous JSON requests only") }
    }
    override fun getReader() = BufferedReader(InputStreamReader(inputStream, characterEncoding ?: "UTF-8"))
}
