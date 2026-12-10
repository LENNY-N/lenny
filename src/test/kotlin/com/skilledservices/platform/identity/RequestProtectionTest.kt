package com.skilledservices.platform.identity

import com.skilledservices.platform.identity.infrastructure.security.*
import jakarta.servlet.FilterChain
import org.junit.jupiter.api.Test
import org.springframework.mock.web.MockHttpServletRequest
import org.springframework.mock.web.MockHttpServletResponse
import tools.jackson.databind.ObjectMapper
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.ZoneId
import java.time.ZoneOffset
import java.util.concurrent.Executors
import java.util.concurrent.Callable
import kotlin.test.*

class RequestProtectionTest {
    @Test
    fun `authentication bursts are atomic and recover when their window expires`() {
        val clock = MutableClock()
        val properties = RequestProtectionProperties(authenticationWindow = Duration.ofSeconds(10), loginLimit = 3)
        val limiter = AuthenticationRequestLimiter(properties, clock)
        val executor = Executors.newFixedThreadPool(8)
        try {
            val results = executor.invokeAll((1..40).map { Callable { limiter.consume("login", "client", 3) } }).map { it.get() }
            assertEquals(3, results.count { it.allowed })
            assertTrue(results.filterNot { it.allowed }.all { it.retryAfterSeconds == 10L })
            assertTrue(limiter.consume("login", "another-client", 3).allowed)
            assertTrue(limiter.consume("register", "client", 3).allowed)
            clock.now = clock.now.plusSeconds(10)
            assertTrue(limiter.consume("login", "client", 3).allowed)
        } finally { executor.shutdownNow() }
    }

    @Test
    fun `tracking is bounded and active buckets cannot be evicted to reset a limit`() {
        val clock = MutableClock()
        val properties = RequestProtectionProperties(maxTrackedClients = 2)
        val limiter = AuthenticationRequestLimiter(properties, clock)
        assertTrue(limiter.consume("login", "first", 1).allowed)
        assertTrue(limiter.consume("login", "second", 1).allowed)
        assertFalse(limiter.consume("login", "third", 1).allowed)
        assertFalse(limiter.consume("login", "first", 1).allowed)
        clock.now = clock.now.plus(properties.authenticationWindow)
        assertTrue(limiter.consume("login", "third", 1).allowed)
    }

    @Test
    fun `changing user agent or spoofing forwarding headers does not reset the servlet client limit`() {
        val properties = RequestProtectionProperties(loginLimit = 2)
        val filter = filter(properties)
        repeat(3) { i ->
            val request = request("{}")
            request.addHeader("User-Agent", "rotated-$i")
            request.addHeader("X-Forwarded-For", "198.51.100.$i")
            val response = MockHttpServletResponse()
            var reached = false
            filter.doFilter(request, response, FilterChain { _, _ -> reached = true })
            assertEquals(i < 2, reached)
            if (i == 2) { assertEquals(429, response.status); assertNotNull(response.getHeader("Retry-After")); assertContains(response.contentAsString, "security.rate_limited") }
        }
    }

    @Test
    fun `known and unknown length JSON bodies have the same byte limit`() {
        val properties = RequestProtectionProperties(maxJsonBodyBytes = 512)
        for (knownLength in listOf(true, false)) {
            for (length in listOf(512, 513)) {
                val raw = request("x".repeat(length), "/api/v1/me/profile")
                val input = if (knownLength) raw else object : jakarta.servlet.http.HttpServletRequestWrapper(raw) {
                    override fun getContentLength() = -1
                    override fun getContentLengthLong() = -1L
                }
                val response = MockHttpServletResponse()
                var received: String? = null
                filter(properties).doFilter(input, response, FilterChain { req, _ -> received = req.reader.readText() })
                if (length == 512) assertEquals("x".repeat(length), received)
                else { assertNull(received); assertEquals(413, response.status) }
            }
        }
    }

    @Test
    fun `JSON media types are case insensitive and multipart uploads remain intact`() {
        val properties = RequestProtectionProperties(maxJsonBodyBytes = 512)
        for (type in listOf("application/JSON", "application/problem+JSON", "multipart/form-data; boundary=test")) {
            val request = request("x".repeat(513), "/api/v1/me/profile")
            request.contentType = type
            val response = MockHttpServletResponse()
            var reached = false
            filter(properties).doFilter(request, response, FilterChain { _, _ -> reached = true })
            assertEquals(type.startsWith("multipart"), reached)
        }
    }

    @Test
    fun `logout is always available and preflight does not consume an authentication allowance`() {
        val properties = RequestProtectionProperties(loginLimit = 1, refreshLimit = 1)
        val filter = filter(properties)
        for (method in listOf("OPTIONS", "POST")) {
            val request = request("{}"); request.method = method
            filter.doFilter(request, MockHttpServletResponse(), FilterChain { _, _ -> })
        }
        repeat(3) { filter.doFilter(request("{}", "/api/v1/auth/logout"), MockHttpServletResponse(), FilterChain { _, _ -> }) }
        val last = MockHttpServletResponse()
        filter.doFilter(request("{}"), last, FilterChain { _, _ -> fail("Expected throttling") })
        assertEquals(429, last.status)
    }

    private fun filter(properties: RequestProtectionProperties): RequestProtectionFilter =
        RequestProtectionFilter(properties, AuthenticationRequestLimiter(properties, MutableClock()), ObjectMapper())
    private fun request(body: String, path: String = "/api/v1/auth/login") = MockHttpServletRequest("POST", path).apply {
        remoteAddr = "198.51.100.1"; contentType = "application/json"; setContent(body.encodeToByteArray())
    }

    @Test
    fun `only configured proxy peers may supply a forwarded client address`() {
        val resolver = ClientAddressResolver(listOf("127.0.0.1/32"))
        for (peer in listOf("198.51.100.1", "127.0.0.1")) {
            val original = request("{}").apply { remoteAddr = peer }
            val forwarded = object : jakarta.servlet.http.HttpServletRequestWrapper(original) {
                override fun getRemoteAddr() = "203.0.113.9"
            }
            assertEquals(if (peer == "127.0.0.1") "203.0.113.9" else peer, resolver.resolve(forwarded))
        }
    }
}

private class MutableClock(var now: Instant = Instant.parse("2026-12-10T00:00:00Z")) : Clock() {
    override fun instant() = now
    override fun getZone(): ZoneId = ZoneOffset.UTC
    override fun withZone(zone: ZoneId): Clock = this
}
