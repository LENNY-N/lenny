package com.skilledservices.platform.integration.mcp

import com.skilledservices.platform.identity.application.AuthService
import com.skilledservices.platform.identity.application.LoginCommand
import com.skilledservices.platform.identity.domain.AccountStore
import com.skilledservices.platform.identity.domain.AccountStatus
import com.skilledservices.platform.identity.domain.IdentityException
import com.skilledservices.platform.identity.infrastructure.security.AuthenticationRequestLimiter
import com.skilledservices.platform.identity.infrastructure.security.ClientAddressResolver
import com.skilledservices.platform.identity.infrastructure.security.RequestProtectionProperties
import com.skilledservices.platform.shared.web.CORRELATION_ID_ATTRIBUTE
import jakarta.servlet.FilterChain
import jakarta.servlet.http.HttpServletRequest
import jakarta.servlet.http.HttpServletResponse
import jakarta.servlet.http.HttpServletResponseWrapper
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty
import org.springframework.boot.context.properties.ConfigurationProperties
import org.springframework.boot.context.properties.EnableConfigurationProperties
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import org.springframework.core.annotation.Order
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.security.authentication.AuthenticationProvider
import org.springframework.security.authentication.AnonymousAuthenticationToken
import org.springframework.security.authentication.BadCredentialsException
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken
import org.springframework.security.config.annotation.web.builders.HttpSecurity
import org.springframework.security.core.Authentication
import org.springframework.security.core.authority.SimpleGrantedAuthority
import org.springframework.security.oauth2.core.OAuth2AccessToken
import org.springframework.security.oauth2.server.authorization.*
import org.springframework.security.oauth2.server.authorization.client.JdbcRegisteredClientRepository
import org.springframework.security.oauth2.server.authorization.client.RegisteredClientRepository
import org.springframework.security.oauth2.server.authorization.settings.AuthorizationServerSettings
import org.springframework.security.oauth2.server.authorization.token.*
import org.springframework.security.web.SecurityFilterChain
import org.springframework.security.web.authentication.LoginUrlAuthenticationEntryPoint
import org.springframework.security.web.authentication.SavedRequestAwareAuthenticationSuccessHandler
import org.springframework.security.web.context.SecurityContextHolderFilter
import org.springframework.security.core.context.SecurityContextHolder
import org.springframework.transaction.PlatformTransactionManager
import org.springframework.transaction.support.TransactionTemplate
import org.springframework.web.filter.OncePerRequestFilter
import org.slf4j.LoggerFactory
import java.net.URI
import java.net.URLEncoder
import java.time.Clock
import java.util.UUID

internal const val MCP_READ_SCOPE = "lenny:read"

@ConfigurationProperties("platform.mcp.oauth")
data class McpOAuthProperties(
    val enabled: Boolean = false,
    val issuer: String = "https://lenny.tera.et",
    val registrationLimit: Int = 10,
    // Exact additional callbacks for explicitly configured local/development clients only.
    val additionalRedirectUris: List<String> = emptyList(),
) {
    val resource: String get() = "$issuer/api/v1/mcp"
    init {
        val uri = URI(issuer)
        require(uri.host != null && uri.userInfo == null && uri.query == null && uri.fragment == null && uri.path.isNullOrEmpty())
        require(uri.scheme == "https" || (uri.scheme == "http" && uri.host in setOf("127.0.0.1", "localhost")))
        require(registrationLimit in 1..1000)
    }
}

@Configuration
@ConditionalOnProperty(name = ["platform.mcp.enabled", "platform.mcp.oauth.enabled"], havingValue = "true")
@EnableConfigurationProperties(McpOAuthProperties::class)
class McpOAuthConfiguration {
    @Bean
    fun mcpRegisteredClients(jdbc: JdbcTemplate): RegisteredClientRepository = JdbcRegisteredClientRepository(jdbc)

    @Bean
    fun mcpAuthorizations(jdbc: JdbcTemplate, clients: RegisteredClientRepository): OAuth2AuthorizationService =
        JdbcOAuth2AuthorizationService(jdbc, clients)

    @Bean
    fun mcpConsents(jdbc: JdbcTemplate, clients: RegisteredClientRepository): OAuth2AuthorizationConsentService =
        JdbcOAuth2AuthorizationConsentService(jdbc, clients)

    @Bean
    fun mcpAuthorizationSettings(properties: McpOAuthProperties): AuthorizationServerSettings =
        AuthorizationServerSettings.builder().issuer(properties.issuer).build()

    @Bean
    fun mcpOAuthAccess(authorizations: OAuth2AuthorizationService, accounts: AccountStore, properties: McpOAuthProperties, clock: Clock) =
        McpOAuthAccess(authorizations, accounts, properties, clock)

    @Bean
    fun mcpTokenGenerator(properties: McpOAuthProperties): OAuth2TokenGenerator<*> {
        val access = OAuth2AccessTokenGenerator()
        access.setAccessTokenCustomizer { context -> context.claims.audience(listOf(properties.resource)) }
        return DelegatingOAuth2TokenGenerator(access, OAuth2RefreshTokenGenerator())
    }

    @Bean
    @Order(0)
    fun mcpOAuthChain(
        http: HttpSecurity, auth: AuthService, accounts: AccountStore,
        properties: McpOAuthProperties, limiter: AuthenticationRequestLimiter,
        protection: RequestProtectionProperties, transactions: PlatformTransactionManager, jdbc: JdbcTemplate,
        authorizations: OAuth2AuthorizationService,
        cors: McpCorsPolicy,
    ): SecurityFilterChain {
        val requestCache = McpOAuthRequestCache()
        val loginSuccess = SavedRequestAwareAuthenticationSuccessHandler().apply {
            setRequestCache(requestCache)
            setDefaultTargetUrl("/mcp/oauth/login?restart")
        }
        http.securityMatcher("/oauth2/**", "/.well-known/oauth-authorization-server", "/.well-known/oauth-protected-resource/**", "/.well-known/oauth-protected-resource", "/mcp/oauth/**")
            .cors { it.configurationSource(cors.oauth) }
            .requestCache { it.requestCache(requestCache) }
            .authorizeHttpRequests { it.requestMatchers("/mcp/oauth/login", "/oauth2/register", "/.well-known/**").permitAll().anyRequest().authenticated() }
            .oauth2AuthorizationServer { server ->
                server.authorizationServerMetadataEndpoint { endpoint ->
                    endpoint.authorizationServerMetadataCustomizer { metadata ->
                        metadata.claim("registration_endpoint", "${properties.issuer}/oauth2/register")
                            .claim("authorization_response_iss_parameter_supported", true)
                            .scopes { it.add(MCP_READ_SCOPE) }
                            .grantTypes { it.clear(); it.addAll(listOf("authorization_code", "refresh_token")) }
                            .tokenEndpointAuthenticationMethods { it.clear(); it.addAll(listOf("client_secret_basic", "client_secret_post")) }
                            .codeChallengeMethods { it.clear(); it.add("S256") }
                    }
                }
                server.authorizationEndpoint { endpoint ->
                    endpoint.consentPage("/mcp/oauth/consent")
                    endpoint.authenticationProviders { providers ->
                        providers.filterIsInstance<org.springframework.security.oauth2.server.authorization.authentication.OAuth2AuthorizationCodeRequestAuthenticationProvider>()
                            .forEach { it.setAuthorizationConsentRequired { true } }
                        providers.filterIsInstance<org.springframework.security.oauth2.server.authorization.authentication.OAuth2AuthorizationConsentAuthenticationProvider>()
                            .forEach { provider -> provider.setAuthorizationConsentCustomizer { context ->
                                // A fresh explicit decline must not inherit an earlier saved approval.
                                val consent = context.getAuthentication<org.springframework.security.oauth2.server.authorization.authentication.OAuth2AuthorizationConsentAuthenticationToken>()
                                if (MCP_READ_SCOPE !in consent.scopes) context.authorizationConsent.authorities { it.clear() }
                            } }
                    }
                }
            }
            .csrf { it.ignoringRequestMatchers("/oauth2/register") }
            .authenticationProvider(object : AuthenticationProvider {
                override fun supports(type: Class<*>) = UsernamePasswordAuthenticationToken::class.java.isAssignableFrom(type)
                override fun authenticate(authentication: Authentication): Authentication {
                    val email = authentication.name
                    val password = authentication.credentials?.toString().orEmpty()
                    if (email.length > 254 || password.length !in 1..128) throw BadCredentialsException("Sign-in failed")
                    val account = try { auth.authenticatePassword(LoginCommand(email, password)) }
                        catch (_: IdentityException) { throw BadCredentialsException("Sign-in failed") }
                    return UsernamePasswordAuthenticationToken.authenticated(
                        "${account.id}:${account.credentialVersion}", null, listOf(SimpleGrantedAuthority("ROLE_MCP_USER")))
                }
            })
            .formLogin { it.loginPage("/mcp/oauth/login").loginProcessingUrl("/mcp/oauth/login").successHandler(loginSuccess).failureUrl("/mcp/oauth/login?error").permitAll() }
            .exceptionHandling {
                it.authenticationEntryPoint(LoginUrlAuthenticationEntryPoint("/mcp/oauth/login"))
                it.accessDeniedHandler { _, response, _ -> response.status = 403 }
            }
            // Browsers also apply form-action to the consent POST's redirect to Google.
            .headers { it.contentSecurityPolicy { c -> c.policyDirectives("default-src 'none'; style-src 'unsafe-inline'; form-action 'self' https://oauth-redirect.googleusercontent.com https://oauth-redirect-sandbox.googleusercontent.com https://oauth-redirect-test.googleusercontent.com https://myaccount.google.com https://accounts.google.com https://gemini.google.com; frame-ancestors 'none'; base-uri 'none'") } }
            .addFilterBefore(McpOAuthRequestGuard(limiter, protection, properties, transactions, jdbc, accounts, authorizations), SecurityContextHolderFilter::class.java)
            .addFilterAfter(object : OncePerRequestFilter() {
                override fun doFilterInternal(request: HttpServletRequest, response: HttpServletResponse, chain: FilterChain) {
                    val authentication = SecurityContextHolder.getContext().authentication
                    val browserPage = request.requestURI == "/oauth2/authorize" || request.requestURI.startsWith("/mcp/oauth/")
                    if (browserPage && authentication is UsernamePasswordAuthenticationToken && !activeMcpPrincipal(authentication.name, accounts)) {
                        SecurityContextHolder.clearContext(); request.getSession(false)?.invalidate()
                        response.sendRedirect("/mcp/oauth/login"); return
                    }
                    chain.doFilter(request, response)
                }
            }, SecurityContextHolderFilter::class.java)
        return http.build()
    }
}

internal fun activeMcpPrincipal(name: String, accounts: AccountStore): Boolean {
    val id = runCatching { UUID.fromString(name.substringBefore(':')) }.getOrNull() ?: return false
    val version = name.substringAfter(':', "").toIntOrNull() ?: return false
    val account = accounts.findById(id) ?: return false
    return account.status == AccountStatus.ACTIVE && account.credentialVersion == version
}

/** OAuth credentials are never forwarded to the private Node companion or accepted by app APIs. */
class McpOAuthAccess(
    private val authorizations: OAuth2AuthorizationService, private val accounts: AccountStore,
    private val properties: McpOAuthProperties, private val clock: Clock,
) {
    fun allows(token: String): Boolean {
        if (token.length !in 32..512) return false
        val authorization = authorizations.findByToken(token, OAuth2TokenType.ACCESS_TOKEN) ?: return false
        val access = authorization.getToken(OAuth2AccessToken::class.java) ?: return false
        return access.isActive && access.token.expiresAt?.isAfter(clock.instant()) == true &&
            MCP_READ_SCOPE in access.token.scopes &&
            (access.claims?.get("aud") as? Collection<*>)?.contains(properties.resource) == true &&
            activeMcpPrincipal(authorization.principalName, accounts)
    }
    fun challenge() = "Bearer resource_metadata=\"${properties.issuer}/.well-known/oauth-protected-resource/api/v1/mcp\", scope=\"$MCP_READ_SCOPE\""
}

private class McpOAuthRequestGuard(
    private val limiter: AuthenticationRequestLimiter, protection: RequestProtectionProperties,
    private val properties: McpOAuthProperties, transactions: PlatformTransactionManager,
    private val jdbc: JdbcTemplate,
    private val accounts: AccountStore, private val authorizations: OAuth2AuthorizationService,
) : OncePerRequestFilter() {
    private val oauthLogger = LoggerFactory.getLogger(McpOAuthRequestGuard::class.java)
    private val addresses = ClientAddressResolver(protection.trustedProxyCidrs)
    private val transaction = TransactionTemplate(transactions)
    override fun doFilterInternal(request: HttpServletRequest, response: HttpServletResponse, chain: FilterChain) {
        response.setHeader("Cache-Control", "no-store")
        val path = request.requestURI
        if (request.method == "POST") {
            if (request.contentLengthLong > 16_384) { response.status = 413; return }
            val limit = when (path) { "/oauth2/register" -> properties.registrationLimit; "/mcp/oauth/login" -> 20; else -> 120 }
            val allowance = limiter.consume("mcp-oauth-$path", addresses.resolve(request), limit)
            if (!allowance.allowed) { response.setHeader("Retry-After", allowance.retryAfterSeconds.toString()); response.status = 429; return }
        }
        if (path in setOf("/oauth2/authorize", "/oauth2/token")) {
            if (path == "/oauth2/authorize" && (request.method == "GET" || request.getParameter("response_type") != null) &&
                (request.getParameter("code_challenge_method") != "S256" ||
                    !Regex("^[A-Za-z0-9_-]{43}$").matches(request.getParameter("code_challenge").orEmpty()))) {
                response.status = 400; response.contentType = "application/json"; response.writer.write("{\"error\":\"invalid_request\"}"); return
            }
            val resources = request.getParameterValues("resource")
            if (resources != null && (resources.size != 1 || resources.single() != properties.resource)) {
                response.status = 400; response.contentType = "application/json"; response.writer.write("{\"error\":\"invalid_target\"}"); return
            }
            if (request.getParameter("code_challenge_method")?.let { it != "S256" } == true) {
                response.status = 400; response.contentType = "application/json"; response.writer.write("{\"error\":\"invalid_request\"}"); return
            }
        }
        // Serialize exchanges for the same code/refresh token, including across backend instances.
        if (request.method == "POST" && path in setOf("/oauth2/token", "/oauth2/revoke")) {
            transaction.executeWithoutResult {
                val value = when {
                    path == "/oauth2/revoke" -> request.getParameter("token")
                    request.getParameter("grant_type") == "authorization_code" -> request.getParameter("code")
                    request.getParameter("grant_type") == "refresh_token" -> request.getParameter("refresh_token")
                    else -> null
                }
                if (value != null && value.length <= 512) {
                    val rows = jdbc.queryForList("select id from oauth2_authorization where authorization_code_value = ? or refresh_token_value = ? or access_token_value = ? for update", value, value, value)
                    val authorization = rows.firstOrNull()?.get("id")?.toString()?.let(authorizations::findById)
                    if (path == "/oauth2/token" && authorization != null && !activeMcpPrincipal(authorization.principalName, accounts)) {
                        response.status = 400; response.contentType = "application/json"; response.writer.write("{\"error\":\"invalid_grant\"}")
                        return@executeWithoutResult
                    }
                }
                chain.doFilter(request, response)
            }
        } else if (path == "/oauth2/authorize") {
            // Preserve Spring's redirect validation and add RFC 9207 issuer identification.
            // Apply to both successful grants and protocol error redirects (including denial).
            chain.doFilter(request, object : HttpServletResponseWrapper(response) {
                private fun identified(location: String): String {
                    val uri = runCatching { URI(location) }.getOrNull() ?: return location
                    val names = uri.rawQuery.orEmpty().split('&').map { it.substringBefore('=') }
                    if ("iss" in names || ("code" !in names && "error" !in names)) return location
                    return location + "&iss=" + URLEncoder.encode(properties.issuer, Charsets.UTF_8)
                }
                override fun sendRedirect(location: String) = super.sendRedirect(identified(location))
                override fun sendRedirect(location: String, status: Int, clearBuffer: Boolean) = super.sendRedirect(identified(location), status, clearBuffer)
                override fun setHeader(name: String, value: String?) = super.setHeader(name, if (name.equals("Location", true) && value != null) identified(value) else value)
                override fun addHeader(name: String, value: String?) = super.addHeader(name, if (name.equals("Location", true) && value != null) identified(value) else value)
                // Do not dispatch protocol errors through the stateless app API's /error
                // route, which would replace the actual failure with a misleading 401.
                override fun sendError(status: Int) = sendError(status, null)
                override fun sendError(status: Int, message: String?) {
                    if (status !in 400..499) { super.sendError(status, message); return }
                    // Only fixed parameter names and diagnostic codes may be exposed/logged.
                    // Never forward exception text, request parameters, cookies or credentials.
                    val parameter = Regex("OAuth 2\\.0 Parameter: ([a-z_]+)").find(message.orEmpty())?.groupValues?.get(1)
                        ?.takeIf { it in setOf("client_id", "state", "scope", "redirect_uri", "response_type", "code_challenge", "code_challenge_method", "principal") }
                        ?: "request"
                    val principal = SecurityContextHolder.getContext().authentication
                    val consentPost = request.method == "POST" && request.getParameter("response_type") == null
                    val reason = when {
                        !consentPost -> "AUTHORIZATION_REQUEST_INVALID"
                        principal == null || principal is AnonymousAuthenticationToken || !principal.isAuthenticated -> "LOGIN_SESSION_MISSING"
                        request.getParameterValues("client_id")?.size != 1 -> "CONSENT_CLIENT_INVALID"
                        request.getParameterValues("state")?.size != 1 -> "CONSENT_STATE_MISSING"
                        parameter == "state" -> "CONSENT_INVALID_OR_ALREADY_USED"
                        parameter == "client_id" -> "CONSENT_CLIENT_INVALID"
                        else -> "CONSENT_REQUEST_INVALID"
                    }
                    val requestId = request.getAttribute(CORRELATION_ID_ATTRIBUTE)?.toString()
                        ?.takeIf { Regex("[A-Za-z0-9._-]{1,128}").matches(it) } ?: UUID.randomUUID().toString()
                    oauthLogger.warn("MCP OAuth authorization rejected reason={} parameter={} requestId={}", reason, parameter, requestId)
                    this.status = status
                    contentType = "application/json"
                    writer.write("{\"error\":\"invalid_request\",\"error_description\":\"Authorization could not be completed.\",\"error_reason\":\"$reason\",\"error_parameter\":\"$parameter\",\"requestId\":\"$requestId\"}")
                }
            })
        } else chain.doFilter(request, response)
    }
}
