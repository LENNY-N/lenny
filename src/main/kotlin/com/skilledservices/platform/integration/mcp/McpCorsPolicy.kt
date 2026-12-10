package com.skilledservices.platform.integration.mcp

import org.springframework.beans.factory.annotation.Value
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty
import org.springframework.stereotype.Component
import org.springframework.web.cors.CorsConfiguration
import org.springframework.web.cors.CorsConfigurationSource

/** These policies apply only to MCP/OAuth chains, never to the normal app API. */
@Component
@ConditionalOnProperty(name = ["platform.mcp.enabled"], havingValue = "true")
class McpCorsPolicy(
    @Value("\${platform.mcp.allowed-origin:}") allowedOrigin: String,
    @Value("\${platform.mcp.oauth.issuer:https://lenny.tera.et}") issuer: String,
    @Value("\${platform.mcp.oauth.enabled:false}") oauthEnabled: Boolean,
) {
    private val origins = (listOf(allowedOrigin, issuer) + if (oauthEnabled) listOf(
        "https://gemini.google.com", "https://oauth-redirect.googleusercontent.com",
        "https://oauth-redirect-sandbox.googleusercontent.com", "https://oauth-redirect-test.googleusercontent.com",
    ) else emptyList()).filter { it.isNotBlank() }.distinct()

    fun allowsMcpOrigin(origin: String): Boolean = origin in origins

    val mcp = CorsConfigurationSource {
        policy(origins, listOf("GET", "POST", "DELETE", "OPTIONS"))
    }

    val oauth = CorsConfigurationSource { request ->
        val path = request.requestURI
        when {
            path.startsWith("/.well-known/") -> policy(listOf("*"), listOf("GET", "OPTIONS"))
            path.startsWith("/mcp/oauth/") || path == "/oauth2/authorize" -> {
                // A redirect chain can taint a browser form's Origin to "null". This is
                // allowed for top-level navigation only; CSRF/consent state still apply.
                val opaqueNavigation = request.getHeader("Origin") == "null" &&
                    request.getHeader("Sec-Fetch-Mode") == "navigate" && request.getHeader("Sec-Fetch-Dest") == "document"
                policy(if (opaqueNavigation) listOf("null") else origins, listOf("GET", "POST", "OPTIONS"), !opaqueNavigation)
            }
            else -> policy(origins, listOf("POST", "OPTIONS"))
        }
    }

    private fun policy(origins: List<String>, methods: List<String>, cookies: Boolean = false) = CorsConfiguration().apply {
        allowedOrigins = origins
        allowedMethods = methods
        allowedHeaders = listOf("Authorization", "Content-Type", "Accept", "MCP-Protocol-Version", "Mcp-Session-Id", "Last-Event-ID", "X-Correlation-ID", "X-CSRF-TOKEN", "X-XSRF-TOKEN")
        exposedHeaders = listOf("WWW-Authenticate", "MCP-Protocol-Version", "Mcp-Session-Id", "X-Correlation-ID", "Retry-After")
        allowCredentials = cookies
        maxAge = 600
    }
}
