package com.skilledservices.platform.integration.mcp

import com.sun.net.httpserver.HttpServer
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Test
import org.springframework.http.HttpHeaders
import org.springframework.mock.web.MockHttpServletRequest
import java.net.InetSocketAddress
import java.net.URI
import java.util.concurrent.ConcurrentLinkedQueue
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class McpProxyControllerTest {
    private val token = "local_test_only_" + "x".repeat(32)
    private val calls = ConcurrentLinkedQueue<Pair<HttpHeaders, ByteArray>>()
    private val upstream = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
        createContext("/mcp") { exchange ->
            val headers = HttpHeaders()
            exchange.requestHeaders.forEach { (name, values) -> headers.addAll(name, values) }
            calls.add(headers to exchange.requestBody.use { it.readAllBytes() })
            exchange.responseHeaders.set(HttpHeaders.CONTENT_TYPE, "application/json")
            exchange.responseHeaders.set(HttpHeaders.SET_COOKIE, "test=internal")
            exchange.sendResponseHeaders(200, RESPONSE.size.toLong())
            exchange.responseBody.use { it.write(RESPONSE) }
        }
        start()
    }
    private val proxy = McpProxyController(URI("http://127.0.0.1:${upstream.address.port}/mcp"), token, "https://lenny.example")

    @AfterEach
    fun stop() = upstream.stop(0)

    @Test
    fun `requires the demo token and blocks a foreign origin before forwarding`() {
        for (authorization in listOf(null, "Bearer wrong", "Basic $token")) {
            val response = proxy.proxy(request(authorization))
            assertEquals(401, response.statusCode.value())
            assertEquals("Bearer", response.headers.getFirst(HttpHeaders.WWW_AUTHENTICATE))
        }
        val rejected = request("Bearer $token").apply { addHeader(HttpHeaders.ORIGIN, "https://other.example") }
        assertEquals(403, proxy.proxy(rejected).statusCode.value())
        assertTrue(calls.isEmpty())
    }

    @Test
    fun `forwards MCP data and only protocol headers to the companion`() {
        val outgoing = request("Bearer $token").apply {
            addHeader(HttpHeaders.ORIGIN, "https://lenny.example")
            addHeader(HttpHeaders.ACCEPT, "application/json, text/event-stream")
            addHeader("MCP-Protocol-Version", "2025-11-25")
            addHeader(HttpHeaders.COOKIE, "test=session")
        }
        val response = proxy.proxy(outgoing)
        assertEquals(200, response.statusCode.value())
        assertContentEquals(RESPONSE, response.body)
        assertEquals("no-store", response.headers.cacheControl)
        assertEquals(null, response.headers.getFirst(HttpHeaders.SET_COOKIE))
        val (headers, body) = calls.single()
        assertContentEquals(REQUEST, body)
        assertEquals("application/json, text/event-stream", headers.getFirst(HttpHeaders.ACCEPT))
        assertEquals("2025-11-25", headers.getFirst("MCP-Protocol-Version"))
        for (name in listOf(HttpHeaders.AUTHORIZATION, HttpHeaders.COOKIE, HttpHeaders.ORIGIN)) {
            assertEquals(null, headers.getFirst(name))
        }
    }

    @Test
    fun `rejects oversized payloads and reports a stopped companion as a bad gateway`() {
        val oversized = request("Bearer $token").apply { setContent(ByteArray(65_537)) }
        assertEquals(413, proxy.proxy(oversized).statusCode.value())
        assertTrue(calls.isEmpty())
        upstream.stop(0)
        assertEquals(502, proxy.proxy(request("Bearer $token")).statusCode.value())
    }

    private fun request(authorization: String?) = MockHttpServletRequest("POST", "/api/v1/mcp").apply {
        authorization?.let { addHeader(HttpHeaders.AUTHORIZATION, it) }
        contentType = "application/json"
        setContent(REQUEST)
    }

    private companion object {
        val REQUEST = """{"jsonrpc":"2.0","id":1,"method":"tools/list"}""".toByteArray()
        val RESPONSE = """{"jsonrpc":"2.0","id":1,"result":{"tools":[]}}""".toByteArray()
    }
}
