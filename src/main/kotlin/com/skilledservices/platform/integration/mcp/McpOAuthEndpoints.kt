package com.skilledservices.platform.integration.mcp

import jakarta.servlet.http.HttpServletRequest
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty
import org.springframework.http.ResponseEntity
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.security.crypto.password.PasswordEncoder
import org.springframework.security.core.Authentication
import com.skilledservices.platform.identity.domain.AccountStore
import org.springframework.security.oauth2.core.AuthorizationGrantType
import org.springframework.security.oauth2.core.ClientAuthenticationMethod
import org.springframework.security.oauth2.server.authorization.client.RegisteredClient
import org.springframework.security.oauth2.server.authorization.client.RegisteredClientRepository
import org.springframework.security.oauth2.server.authorization.settings.ClientSettings
import org.springframework.security.oauth2.server.authorization.settings.OAuth2TokenFormat
import org.springframework.security.oauth2.server.authorization.settings.TokenSettings
import org.springframework.security.web.csrf.CsrfToken
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RestController
import org.springframework.web.util.HtmlUtils
import tools.jackson.databind.ObjectMapper
import java.net.URI
import java.security.SecureRandom
import java.time.Clock
import java.time.Duration
import java.util.Base64
import java.util.UUID

@RestController
@ConditionalOnProperty(name = ["platform.mcp.enabled", "platform.mcp.oauth.enabled"], havingValue = "true")
class McpOAuthEndpoints(
    private val properties: McpOAuthProperties, private val clients: RegisteredClientRepository,
    private val encoder: PasswordEncoder, private val jdbc: JdbcTemplate, private val json: ObjectMapper,
    private val clock: Clock,
    private val accounts: AccountStore,
) {
    private val random = SecureRandom()

    @GetMapping("/.well-known/oauth-protected-resource", "/.well-known/oauth-protected-resource/api/v1/mcp")
    fun resourceMetadata() = mapOf(
        "resource" to properties.resource, "resource_name" to "Lenny marketplace (read-only)",
        "authorization_servers" to listOf(properties.issuer), "scopes_supported" to listOf(MCP_READ_SCOPE),
        "bearer_methods_supported" to listOf("header"),
    )

    /** RFC 7591 registration: no outbound URLs are fetched; each redirect is bound exactly. */
    @PostMapping("/oauth2/register", consumes = ["application/json"])
    fun register(request: HttpServletRequest): ResponseEntity<*> {
        val raw = request.inputStream.readNBytes(16_385)
        if (raw.size > 16_384) return error("invalid_client_metadata", 413)
        val metadata = runCatching { json.readValue(raw, McpClientRegistration::class.java) }.getOrNull()
            ?: return error("invalid_client_metadata")
        val redirects = metadata.redirect_uris
        if (redirects.isEmpty() || redirects.size > 6 || redirects.distinct().size != redirects.size ||
            redirects.any { !allowedRedirect(it) }) return error("invalid_redirect_uri")
        if (metadata.grant_types.any { it !in setOf("authorization_code", "refresh_token") } ||
            "authorization_code" !in metadata.grant_types || metadata.response_types != listOf("code") ||
            metadata.scope?.let { it != MCP_READ_SCOPE } == true ||
            metadata.token_endpoint_auth_method !in setOf("client_secret_basic", "client_secret_post")) return error("invalid_client_metadata")
        // Bound persistent storage even when registration is called from many addresses.
        if ((jdbc.queryForObject("select count(*) from oauth2_registered_client", Long::class.java) ?: 0) >= 2000) {
            return error("temporarily_unavailable", 503)
        }
        val secret = Base64.getUrlEncoder().withoutPadding().encodeToString(ByteArray(32).also(random::nextBytes))
        val clientId = UUID.randomUUID().toString()
        val now = clock.instant()
        clients.save(RegisteredClient.withId(UUID.randomUUID().toString()).clientId(clientId).clientIdIssuedAt(now)
            .clientName("Gemini — Lenny read-only access")
            .clientSecret(requireNotNull(encoder.encode(secret)))
            .clientAuthenticationMethod(if (metadata.token_endpoint_auth_method == "client_secret_post") ClientAuthenticationMethod.CLIENT_SECRET_POST else ClientAuthenticationMethod.CLIENT_SECRET_BASIC)
            .authorizationGrantType(AuthorizationGrantType.AUTHORIZATION_CODE)
            .authorizationGrantType(AuthorizationGrantType.REFRESH_TOKEN)
            .redirectUris { it.addAll(redirects) }.scope(MCP_READ_SCOPE)
            .clientSettings(ClientSettings.builder().requireProofKey(true).requireAuthorizationConsent(true).build())
            .tokenSettings(TokenSettings.builder().accessTokenFormat(OAuth2TokenFormat.REFERENCE)
                .authorizationCodeTimeToLive(Duration.ofMinutes(2)).accessTokenTimeToLive(Duration.ofMinutes(10))
                .refreshTokenTimeToLive(Duration.ofDays(14)).reuseRefreshTokens(false).build()).build())
        return ResponseEntity.status(201).header("Cache-Control", "no-store").body(mapOf(
            "client_id" to clientId, "client_secret" to secret, "client_id_issued_at" to now.epochSecond,
            "client_secret_expires_at" to 0, "client_name" to "Gemini — Lenny read-only access",
            "redirect_uris" to redirects, "grant_types" to listOf("authorization_code", "refresh_token"),
            "response_types" to listOf("code"), "token_endpoint_auth_method" to metadata.token_endpoint_auth_method,
            "scope" to MCP_READ_SCOPE,
        ))
    }

    internal fun allowedRedirect(value: String): Boolean {
        if (value.length > 500 || value.any { it.isWhitespace() || it.code < 32 }) return false
        if (value in properties.additionalRedirectUris) return true
        val uri = runCatching { URI(value) }.getOrNull() ?: return false
        return uri.scheme == "https" && uri.host in setOf("oauth-redirect.googleusercontent.com", "oauth-redirect-sandbox.googleusercontent.com", "oauth-redirect-test.googleusercontent.com") &&
            uri.port == -1 && uri.userInfo == null && uri.query == null && uri.fragment == null &&
            uri.normalize().path == uri.path && Regex("^/(r|a)/[A-Za-z0-9_.~-]{1,300}$").matches(uri.rawPath.orEmpty())
    }

    @GetMapping("/mcp/oauth/login", produces = ["text/html"])
    fun login(request: HttpServletRequest): ResponseEntity<String> {
        if (request.getParameter("restart") != null) {
            return ResponseEntity.badRequest().header("Cache-Control", "no-store").body("""
                <!doctype html><html lang="en"><head><meta charset="utf-8"><meta name="viewport" content="width=device-width,initial-scale=1"><title>Reconnect Lenny</title></head>
                <body><main><h1>Reconnect from Gemini</h1><p>The authorization request is missing or expired. Return to Gemini’s Connected Apps settings and start the Lenny connection again.</p><p>Your Lenny website is <a href="https://lenny-app.tera.et/">lenny-app.tera.et</a>. Signing in there does not replace this authorization step.</p></main></body></html>
            """.trimIndent())
        }
        val csrf = request.getAttribute(CsrfToken::class.java.name) as CsrfToken
        val error = if (request.getParameter("error") != null) "<p role=\"alert\">Sign-in failed. Check your email and password and make sure your email is verified.</p>" else ""
        return ResponseEntity.ok().header("Cache-Control", "no-store").body("""
            <!doctype html><html lang="en"><head><meta charset="utf-8"><meta name="viewport" content="width=device-width,initial-scale=1"><title>Connect Lenny</title>
            <style>body{font:1rem system-ui,sans-serif;background:#f5f5f2;color:#142c2b;margin:0;padding:32px 16px}main{max-width:420px;margin:8vh auto;background:white;padding:32px;border-radius:12px}label,input,button{display:block;width:100%;box-sizing:border-box}input,button{padding:12px;margin:8px 0 24px;font:inherit}button{background:#105d58;color:white;border:0;border-radius:6px;cursor:pointer}a{color:#105d58}p{line-height:1.5}input:focus-visible,button:focus-visible,a:focus-visible{outline:3px solid #917000;outline-offset:3px}</style></head>
            <body><main><h1>Connect Lenny</h1><p>Sign in with your existing Lenny email and password. Next, you’ll review read-only access to marketplace tools. This does not allow bookings, payments, or private messages.</p>$error
            <form method="post" action="/mcp/oauth/login"><input type="hidden" name="${HtmlUtils.htmlEscape(csrf.parameterName)}" value="${HtmlUtils.htmlEscape(csrf.token)}">
            <label for="username">Email</label><input id="username" name="username" type="email" required maxlength="254" autocomplete="username">
            <label for="password">Password</label><input id="password" name="password" type="password" required maxlength="128" autocomplete="current-password">
            <button type="submit">Continue to permissions</button></form><a href="https://lenny-app.tera.et/login">Need help signing in?</a></main></body></html>
        """.trimIndent())
    }

    @GetMapping("/mcp/oauth/consent", produces = ["text/html"])
    fun consent(request: HttpServletRequest, authentication: Authentication): ResponseEntity<String> {
        val clientId = request.getParameter("client_id").orEmpty()
        val state = request.getParameter("state").orEmpty()
        val client = clients.findByClientId(clientId)
        if (client == null || state.isEmpty() || state.length > 500 || request.getParameter("scope") != MCP_READ_SCOPE) {
            return ResponseEntity.badRequest().body("Invalid authorization request. Reconnect from Gemini.")
        }
        val account = accounts.findById(UUID.fromString(authentication.name.substringBefore(':')))
        val email = HtmlUtils.htmlEscape(account?.email.orEmpty())
        val csrf = request.getAttribute(CsrfToken::class.java.name) as CsrfToken
        return ResponseEntity.ok().header("Cache-Control", "no-store").body("""
            <!doctype html><html lang="en"><head><meta charset="utf-8"><meta name="viewport" content="width=device-width,initial-scale=1"><title>Lenny permissions</title>
            <style>body{font:1rem system-ui,sans-serif;background:#f5f5f2;color:#142c2b;margin:0;padding:32px 16px}main{max-width:440px;margin:8vh auto;background:white;padding:32px;border-radius:12px}p,li{line-height:1.5}button{display:block;width:100%;padding:12px;margin-top:16px;font:inherit;border:1px solid #105d58;border-radius:6px;cursor:pointer;background:#105d58;color:white}.secondary{background:white;color:#105d58}button:focus-visible{outline:3px solid #917000;outline-offset:3px}</style></head>
            <body><main><h1>Allow Gemini to connect?</h1><p>Signed in to Lenny as <strong>$email</strong>.</p><p>Gemini will be able to:</p>
            <ul><li>Search publicly listed providers.</li><li>Read service categories, backend health, and API documentation.</li></ul>
            <p>This does not share your private profile, bookings, payments, or messages. You can disconnect the app in Gemini’s Connected Apps settings.</p>
            <form method="post" action="/oauth2/authorize"><input type="hidden" name="client_id" value="${HtmlUtils.htmlEscape(clientId)}"><input type="hidden" name="state" value="${HtmlUtils.htmlEscape(state)}"><input type="hidden" name="${HtmlUtils.htmlEscape(csrf.parameterName)}" value="${HtmlUtils.htmlEscape(csrf.token)}">
            <button type="submit" name="scope" value="$MCP_READ_SCOPE">Allow read-only access</button><button type="submit" class="secondary">Decline</button></form></main></body></html>
        """.trimIndent())
    }

    private fun error(code: String, status: Int = 400) = ResponseEntity.status(status).header("Cache-Control", "no-store").body(mapOf("error" to code))
}

data class McpClientRegistration(
    val redirect_uris: List<String> = emptyList(),
    val grant_types: List<String> = listOf("authorization_code", "refresh_token"),
    val response_types: List<String> = listOf("code"),
    val token_endpoint_auth_method: String = "client_secret_basic",
    val scope: String? = null,
)
