package com.skilledservices.platform.integration.mcp

import io.swagger.v3.oas.annotations.Hidden
import jakarta.servlet.http.HttpServletRequest
import org.springframework.beans.factory.annotation.Value
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import org.springframework.beans.factory.ObjectProvider
import org.springframework.core.annotation.Order
import org.springframework.http.HttpHeaders
import org.springframework.http.ResponseEntity
import org.springframework.security.config.annotation.web.builders.HttpSecurity
import org.springframework.security.config.http.SessionCreationPolicy
import org.springframework.security.web.SecurityFilterChain
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RequestMethod
import org.springframework.web.bind.annotation.RestController
import java.io.IOException
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.security.MessageDigest
import java.time.Duration
import java.util.Collections

private const val MCP_PATH = "/api/v1/mcp"
private const val MAX_REQUEST_BYTES = 64 * 1024

@Configuration
@ConditionalOnProperty(name = ["platform.mcp.enabled"], havingValue = "true")
class McpSecurityConfiguration {
    @Bean
    @Order(1)
    fun mcpSecurityFilterChain(http: HttpSecurity, cors: McpCorsPolicy): SecurityFilterChain = http
        .securityMatcher(MCP_PATH)
        .cors { it.configurationSource(cors.mcp) }
        .csrf { it.disable() }
        .sessionManagement { it.sessionCreationPolicy(SessionCreationPolicy.STATELESS) }
        // The controller uses a separate demo credential and never grants access to a Lenny account.
        .authorizeHttpRequests { it.anyRequest().permitAll() }
        .build()
}

@Hidden
@RestController
@ConditionalOnProperty(name = ["platform.mcp.enabled"], havingValue = "true")
class McpProxyController(
    @Value("\${platform.mcp.upstream}") upstream: URI,
    @Value("\${platform.mcp.token}") token: String,
    @Value("\${platform.mcp.allowed-origin:}") private val allowedOrigin: String,
    private val oauth: ObjectProvider<McpOAuthAccess>? = null,
    private val cors: McpCorsPolicy? = null,
) {
    private val destination = upstream.also {
        require(it.scheme == "http" && it.host != null && it.path == "/mcp" && it.userInfo == null && it.query == null && it.fragment == null) {
            "Configure an internal MCP HTTP endpoint ending in /mcp"
        }
    }
    private val credential = token.also {
        require(it.isEmpty() || it.matches(Regex("[A-Za-z0-9_-]{43,128}"))) { "Configure a dedicated MCP demo token" }
    }.toByteArray()
    init { require(credential.isNotEmpty() || oauth?.getIfAvailable() != null) { "Configure MCP OAuth or a dedicated demo token" } }
    private val client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(2)).build()

    @RequestMapping(value = [MCP_PATH], method = [RequestMethod.POST, RequestMethod.GET, RequestMethod.DELETE])
    fun proxy(request: HttpServletRequest): ResponseEntity<ByteArray> {
        val origin = request.getHeader(HttpHeaders.ORIGIN)
        if (origin != null && origin != allowedOrigin && cors?.allowsMcpOrigin(origin) != true) return emptyResponse(403)

        val auth = request.getHeader(HttpHeaders.AUTHORIZATION)
        val bearer = auth?.takeIf { it.startsWith("Bearer ", ignoreCase = true) }?.substring(7)
        val oauthAccess = oauth?.getIfAvailable()
        if (bearer == null || !((credential.isNotEmpty() && MessageDigest.isEqual(credential, bearer.toByteArray())) || oauthAccess?.allows(bearer) == true)
        ) return ResponseEntity.status(401).header(HttpHeaders.WWW_AUTHENTICATE, oauthAccess?.challenge() ?: "Bearer")
            .header(HttpHeaders.CACHE_CONTROL, "no-store").build()

        if (request.method != "POST") return ResponseEntity.status(405).header(HttpHeaders.ALLOW, "POST")
            .header(HttpHeaders.CACHE_CONTROL, "no-store").build()

        if (request.contentLengthLong > MAX_REQUEST_BYTES) return emptyResponse(413)
        val body = try {
            request.inputStream.readNBytes(MAX_REQUEST_BYTES + 1)
        } catch (_: IOException) {
            return emptyResponse(400)
        }
        if (body.size > MAX_REQUEST_BYTES) return emptyResponse(413)

        val outgoing = HttpRequest.newBuilder(destination)
            .timeout(Duration.ofSeconds(12))
            .POST(HttpRequest.BodyPublishers.ofByteArray(body))
        for (header in listOf(HttpHeaders.ACCEPT, HttpHeaders.CONTENT_TYPE, "MCP-Protocol-Version")) {
            val values = Collections.list(request.getHeaders(header))
            if (values.isNotEmpty()) outgoing.header(header, values.joinToString(", "))
        }
        return try {
            val incoming = client.send(outgoing.build(), HttpResponse.BodyHandlers.ofByteArray())
            val response = ResponseEntity.status(incoming.statusCode()).header(HttpHeaders.CACHE_CONTROL, "no-store")
            for (header in listOf(HttpHeaders.CONTENT_TYPE, HttpHeaders.RETRY_AFTER)) {
                incoming.headers().firstValue(header).ifPresent { response.header(header, it) }
            }
            response.body(incoming.body())
        } catch (_: IOException) {
            emptyResponse(502)
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
            emptyResponse(503)
        }
    }

    private fun emptyResponse(status: Int): ResponseEntity<ByteArray> =
        ResponseEntity.status(status).header(HttpHeaders.CACHE_CONTROL, "no-store").build()
}
