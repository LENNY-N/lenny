package com.skilledservices.platform.integration.mcp

import com.skilledservices.platform.shared.web.CORRELATION_ID_ATTRIBUTE
import jakarta.servlet.FilterChain
import jakarta.servlet.http.HttpServletRequest
import jakarta.servlet.http.HttpServletResponse
import org.slf4j.LoggerFactory
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty
import org.springframework.core.Ordered
import org.springframework.core.annotation.Order
import org.springframework.stereotype.Component
import org.springframework.web.filter.OncePerRequestFilter
import java.net.URI

/** Trace the OAuth hand-off without recording URLs, parameters, accounts or credentials. */
@Component
@Order(Ordered.HIGHEST_PRECEDENCE + 20)
@ConditionalOnProperty(name = ["platform.mcp.enabled", "platform.mcp.oauth.enabled"], havingValue = "true")
class McpOAuthAuditFilter(properties: McpOAuthProperties) : OncePerRequestFilter() {
    private val audit = LoggerFactory.getLogger(McpOAuthAuditFilter::class.java)
    private val issuer = properties.issuer
    private val issuerHost = URI(issuer).host
    private val paths = setOf("/oauth2/register", "/oauth2/authorize", "/oauth2/token", "/oauth2/revoke", "/oauth2/introspect", "/mcp/oauth/login", "/mcp/oauth/consent")

    override fun shouldNotFilter(request: HttpServletRequest) = request.requestURI.removePrefix(request.contextPath) !in paths

    override fun doFilterInternal(request: HttpServletRequest, response: HttpServletResponse, chain: FilterChain) {
        var failed = false
        try {
            chain.doFilter(request, response)
        } catch (exception: Exception) {
            failed = true
            throw exception
        } finally {
            val destination = response.getHeader("Location")?.let { value ->
                when (runCatching { URI(value).host }.getOrNull()) {
                    null -> "LOCAL"
                    issuerHost -> "LENNY"
                    "oauth-redirect.googleusercontent.com", "oauth-redirect-sandbox.googleusercontent.com", "oauth-redirect-test.googleusercontent.com" -> "GOOGLE_CALLBACK"
                    "myaccount.google.com", "accounts.google.com" -> "GOOGLE_ACCOUNT"
                    "gemini.google.com" -> "GEMINI"
                    else -> "OTHER"
                }
            } ?: "NONE"
            val origin = when (request.getHeader("Origin")) {
                null -> "NONE"
                "null" -> "OPAQUE"
                issuer -> "LENNY"
                "https://gemini.google.com" -> "GEMINI"
                "https://myaccount.google.com", "https://accounts.google.com" -> "GOOGLE_ACCOUNT"
                "https://oauth-redirect.googleusercontent.com", "https://oauth-redirect-sandbox.googleusercontent.com", "https://oauth-redirect-test.googleusercontent.com" -> "GOOGLE_CALLBACK"
                else -> "OTHER"
            }
            val requestId = request.getAttribute(CORRELATION_ID_ATTRIBUTE)?.toString()
                ?.takeIf { Regex("[A-Za-z0-9._-]{1,128}").matches(it) } ?: "unavailable"
            audit.info("MCP OAuth request method={} path={} status={} destination={} origin={} requestId={}",
                request.method.takeIf { it in setOf("GET", "POST", "OPTIONS", "HEAD") } ?: "OTHER",
                request.requestURI.removePrefix(request.contextPath), if (failed) 500 else response.status, destination, origin, requestId)
        }
    }
}
