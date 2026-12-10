package com.skilledservices.platform.integration.mcp

import com.skilledservices.platform.identity.domain.*
import com.sun.net.httpserver.HttpServer
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.test.web.server.LocalServerPort
import org.springframework.boot.testcontainers.service.connection.ServiceConnection
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.test.context.DynamicPropertyRegistry
import org.springframework.test.context.DynamicPropertySource
import org.testcontainers.junit.jupiter.Container
import org.testcontainers.junit.jupiter.Testcontainers
import org.testcontainers.postgresql.PostgreSQLContainer
import tools.jackson.databind.JsonNode
import tools.jackson.databind.ObjectMapper
import java.net.*
import java.net.http.*
import java.security.MessageDigest
import java.time.Instant
import java.util.*
import java.util.concurrent.CompletableFuture
import kotlin.test.*

/** Real browser-style HTTP sessions, complete security chains and disposable PostgreSQL. */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = [
    "platform.mcp.enabled=true", "platform.mcp.oauth.enabled=true", "platform.mcp.token=",
    "platform.mcp.oauth.issuer=https://lenny.tera.et", "platform.protected-storage.local-root=build/test-mcp-oauth",
    "platform.mcp.oauth.registration-limit=100",
])
@Testcontainers
class McpOAuthE2ETest {
    @LocalServerPort private var port = 0
    @Autowired private lateinit var json: ObjectMapper
    @Autowired private lateinit var accounts: AccountStore
    @Autowired private lateinit var passwords: PasswordHashPort
    @Autowired private lateinit var jdbc: JdbcTemplate
    private val browser = HttpClient.newBuilder().cookieHandler(CookieManager(null, CookiePolicy.ACCEPT_ALL)).followRedirects(HttpClient.Redirect.NEVER).build()
    private val callback = "https://oauth-redirect.googleusercontent.com/r/lenny-${UUID.randomUUID()}"
    private val verifier = "v".repeat(64)
    private val resource = "https://lenny.tera.et/api/v1/mcp"

    @Test fun `OAuth audit traces redirects and failures without recording secrets`() {
        val audit = org.slf4j.LoggerFactory.getLogger(McpOAuthAuditFilter::class.java) as ch.qos.logback.classic.Logger
        val captured = ch.qos.logback.core.read.ListAppender<ch.qos.logback.classic.spi.ILoggingEvent>()
        captured.start(); audit.addAppender(captured)
        try {
            val client = register(); val account = account()
            val code = authorize(client, account)
            assertEquals(200, exchange(client, code).statusCode())
            call("GET", "/mcp/oauth/login?private=must-not-log-query", headers = mapOf("Origin" to "https://untrusted.example/private-origin", "X-Correlation-ID" to "oauth-audit-check"))
            val lines = captured.list.map { it.formattedMessage }
            assertTrue(lines.any { it.contains("path=/oauth2/authorize status=302 destination=GOOGLE_CALLBACK") })
            assertTrue(lines.any { it.contains("path=/oauth2/token status=200") })
            assertTrue(lines.any { it.contains("status=403") && it.contains("origin=OTHER requestId=oauth-audit-check") })
            val output = lines.joinToString("\n")
            for (secret in listOf(code, client["client_secret"].asString(), account.email!!, PASSWORD, "must-not-log-query", "untrusted.example")) {
                assertFalse(output.contains(secret), "OAuth audit must omit credentials and request values")
            }
        } finally {
            audit.detachAppender(captured); captured.stop()
        }
    }

    @Test fun `discovery advertises OAuth with registration PKCE and resource challenge`() {
        val metadata = body(call("GET", "/.well-known/oauth-authorization-server"))
        assertEquals("https://lenny.tera.et/oauth2/register", metadata["registration_endpoint"].asString())
        assertTrue(metadata["code_challenge_methods_supported"].any { it.asString() == "S256" })
        val protected = body(call("GET", "/.well-known/oauth-protected-resource/api/v1/mcp"))
        assertEquals(resource, protected["resource"].asString())
        val denied = call("POST", "/api/v1/mcp", "{}", "application/json")
        assertEquals(401, denied.statusCode())
        assertContains(denied.headers().firstValue("WWW-Authenticate").orElse(""), "resource_metadata=")
        val probe = call("GET", "/api/v1/mcp")
        assertEquals(401, probe.statusCode())
        assertContains(probe.headers().firstValue("WWW-Authenticate").orElse(""), "resource_metadata=")
    }

    @Test fun `Gemini CORS preflights and authentication challenges work without opening the app API`() {
        val origin = "https://gemini.google.com"
        for ((path, method) in listOf("/api/v1/mcp" to "POST", "/oauth2/register" to "POST", "/oauth2/token" to "POST", "/.well-known/oauth-authorization-server" to "GET", "/.well-known/oauth-protected-resource/api/v1/mcp" to "GET")) {
            val preflight = call("OPTIONS", path, headers = mapOf("Origin" to origin, "Access-Control-Request-Method" to method, "Access-Control-Request-Headers" to "authorization,content-type,mcp-protocol-version"))
            assertEquals(200, preflight.statusCode(), "Preflight rejected for $path")
            assertTrue(preflight.headers().firstValue("Access-Control-Allow-Origin").orElse("") in setOf(origin, "*"))
        }
        val denied = call("POST", "/api/v1/mcp", "{}", "application/json", headers = mapOf("Origin" to origin))
        assertEquals(401, denied.statusCode())
        assertEquals(origin, denied.headers().firstValue("Access-Control-Allow-Origin").orElse(""))
        assertContains(denied.headers().firstValue("Access-Control-Expose-Headers").orElse("").lowercase(), "www-authenticate")
        for (path in listOf("/api/v1/mcp", "/oauth2/token", "/mcp/oauth/login", "/api/v1/me")) {
            val rejected = call("OPTIONS", path, headers = mapOf("Origin" to "https://evil.example", "Access-Control-Request-Method" to "POST"))
            assertEquals(403, rejected.statusCode())
            assertFalse(rejected.headers().firstValue("Access-Control-Allow-Origin").isPresent)
        }
        assertEquals(403, call("OPTIONS", "/api/v1/me", headers = mapOf("Origin" to origin, "Access-Control-Request-Method" to "GET")).statusCode())
    }

    @Test fun `authorization form POST survives login and follows the saved redirect into consent`() {
        val client = register(); val account = account()
        val query = authorizationUrl(client).substringAfter('?') + "&username=not-a-login&password=must-not-replay&_csrf=must-not-replay"
        val initial = call("POST", "/oauth2/authorize", query, "application/x-www-form-urlencoded", headers = mapOf("Origin" to "https://gemini.google.com", "Sec-Fetch-Mode" to "navigate", "Sec-Fetch-Dest" to "document"))
        assertEquals(302, initial.statusCode(), "Initial authorization POST must lead to login")
        val login = call("GET", "/mcp/oauth/login")
        val signedIn = call("POST", "/mcp/oauth/login", form(mapOf("username" to account.email!!, "password" to PASSWORD, "_csrf" to input(login.body(), "_csrf"))), "application/x-www-form-urlencoded", headers = mapOf("Origin" to "null", "Sec-Fetch-Mode" to "navigate", "Sec-Fetch-Dest" to "document"))
        assertEquals(302, signedIn.statusCode())
        val resume = URI(signedIn.headers().firstValue("Location").orElseThrow())
        assertEquals("/oauth2/authorize", resume.path)
        for (excluded in listOf("username=", "password=", "_csrf=", "must-not-replay")) assertFalse(resume.rawQuery.contains(excluded))
        val continued = call("GET", resume.rawPath + (resume.rawQuery?.let { "?$it" } ?: ""))
        assertEquals(302, continued.statusCode(), "Saved authorization must survive login")
        assertEquals("/mcp/oauth/consent", URI(continued.headers().firstValue("Location").orElseThrow()).path)
    }

    @Test fun `orphaned logins and invalid authorization posts show recoverable errors rather than app 401`() {
        val account = account()
        val login = call("GET", "/mcp/oauth/login")
        val signedIn = call("POST", "/mcp/oauth/login", form(mapOf("username" to account.email!!, "password" to PASSWORD, "_csrf" to input(login.body(), "_csrf"))), "application/x-www-form-urlencoded")
        val target = URI(signedIn.headers().firstValue("Location").orElseThrow())
        assertEquals("/mcp/oauth/login", target.path)
        assertContains(target.rawQuery, "restart")
        val expired = call("GET", target.rawPath + "?" + target.rawQuery)
        assertEquals(400, expired.statusCode())
        assertContains(expired.body(), "Reconnect from Gemini")
        val invalid = call("POST", "/oauth2/authorize", "", "application/x-www-form-urlencoded")
        assertEquals(400, invalid.statusCode())
        assertContains(invalid.body(), "invalid_request")
        assertFalse(invalid.body().contains("security.authentication_required"))
    }

    @Test fun `consent diagnoses a missing session without consuming the valid approval`() {
        val client = register(); val account = account()
        val consent = beginConsent(client, account)
        val fields = mapOf("client_id" to client["client_id"].asString(), "state" to input(consent.body(), "state"), "scope" to MCP_READ_SCOPE)
        val isolatedBrowser = HttpClient.newBuilder().followRedirects(HttpClient.Redirect.NEVER).build()
        val request = HttpRequest.newBuilder(URI("http://127.0.0.1:$port/oauth2/authorize"))
            .header("Content-Type", "application/x-www-form-urlencoded").header("X-Correlation-ID", "consent-session-check")
            .POST(HttpRequest.BodyPublishers.ofString(form(fields))).build()
        val rejected = isolatedBrowser.send(request, HttpResponse.BodyHandlers.ofString())
        assertEquals(302, rejected.statusCode(), "Lost browser sessions must lead back to login")
        assertEquals("/mcp/oauth/login", URI(rejected.headers().firstValue("Location").orElseThrow()).path)
        for (secret in listOf(fields.getValue("state"), account.email!!, PASSWORD, client["client_secret"].asString())) {
            assertFalse(rejected.body().contains(secret))
        }
        val approved = call("POST", "/oauth2/authorize", form(fields), "application/x-www-form-urlencoded")
        assertEquals(302, approved.statusCode(), "Missing-session attempt must not consume consent")
        assertContains(approved.headers().firstValue("Location").orElseThrow(), "code=")
        val replay = call("POST", "/oauth2/authorize", form(fields), "application/x-www-form-urlencoded")
        val error = body(replay, 400)
        assertEquals("CONSENT_INVALID_OR_ALREADY_USED", error["error_reason"].asString())
        assertEquals("state", error["error_parameter"].asString())
        assertTrue(error["requestId"].asString().isNotBlank())
        assertFalse(replay.body().contains(fields.getValue("state")))
    }

    @Test fun `browser login accepts Gemini and opaque navigation origins while CSRF stays required`() {
        val account = account()
        for (origin in listOf("https://gemini.google.com", "null")) {
            val login = call("GET", "/mcp/oauth/login")
            val headers = mapOf("Origin" to origin, "Sec-Fetch-Mode" to "navigate", "Sec-Fetch-Dest" to "document")
            val result = call("POST", "/mcp/oauth/login", form(mapOf("username" to account.email!!, "password" to PASSWORD, "_csrf" to input(login.body(), "_csrf"))), "application/x-www-form-urlencoded", headers = headers)
            assertEquals(302, result.statusCode())
            assertFalse(result.headers().firstValue("Location").orElse("").contains("error"))
            val missingCsrf = call("POST", "/mcp/oauth/login", form(mapOf("username" to account.email!!, "password" to PASSWORD)), "application/x-www-form-urlencoded", headers = headers)
            assertEquals(403, missingCsrf.statusCode())
        }
        val opaqueScript = call("GET", "/mcp/oauth/login", headers = mapOf("Origin" to "null", "Sec-Fetch-Mode" to "cors", "Sec-Fetch-Dest" to "empty"))
        assertEquals(403, opaqueScript.statusCode())
    }

    @Test fun `registration binds exact Google callbacks and rejects unsafe clients`() {
        val client = register()
        assertEquals(43, client["client_secret"].asString().length)
        val stored = jdbc.queryForObject("select client_secret from oauth2_registered_client where client_id=?", String::class.java, client["client_id"].asString())!!
        assertTrue(stored.startsWith("\$2")); assertFalse(stored.contains(client["client_secret"].asString()))
        for (url in listOf("https://evil.example/r/test", "https://oauth-redirect.googleusercontent.com.evil.example/r/test", "https://oauth-redirect.googleusercontent.com/r/*", "https://oauth-redirect.googleusercontent.com/r/test?next=evil", "http://oauth-redirect.googleusercontent.com/r/test")) {
            val response = call("POST", "/oauth2/register", json.writeValueAsString(mapOf("redirect_uris" to listOf(url))), "application/json")
            assertEquals(400, response.statusCode()); assertEquals("invalid_redirect_uri", json.readTree(response.body())["error"].asString())
        }
        assertEquals(400, call("POST", "/oauth2/register", """{"redirect_uris":["$callback"],"grant_types":["client_credentials"]}""", "application/json").statusCode())
    }

    @Test fun `login consent code exchange MCP access refresh rotation and revocation work`() {
        val client = register(); val account = account()
        val code = authorize(client, account)
        val tokens = body(exchange(client, code))
        assertEquals(MCP_READ_SCOPE, tokens["scope"].asString())
        assertTrue(tokens["expires_in"].asInt() in 595..600)
        val access = tokens["access_token"].asString()
        assertEquals(200, mcp(access).statusCode())
        assertEquals(401, call("GET", "/api/v1/me", token = access).statusCode())
        val refresh = tokens["refresh_token"].asString()
        val rotated = body(token(client, mapOf("grant_type" to "refresh_token", "refresh_token" to refresh)))
        assertNotEquals(refresh, rotated["refresh_token"].asString())
        assertEquals(400, token(client, mapOf("grant_type" to "refresh_token", "refresh_token" to refresh)).statusCode())
        assertEquals(200, mcp(rotated["access_token"].asString()).statusCode())
        assertEquals(200, call("POST", "/oauth2/revoke", form(credentials(client) + ("token" to rotated["access_token"].asString())), "application/x-www-form-urlencoded").statusCode())
        assertEquals(401, mcp(rotated["access_token"].asString()).statusCode())
    }

    @Test fun `PKCE callback scope resource CSRF and client-secret validation fail closed`() {
        val client = register(); val account = account(); val code = authorize(client, account)
        assertEquals(400, exchange(client, code, "x".repeat(64)).statusCode())
        val second = authorize(client, account)
        val wrongSecret = client.deepCopy()
        // Use a separate request to avoid ever printing a credential in assertion messages.
        val denied = call("POST", "/oauth2/token", form(credentials(wrongSecret) + mapOf("client_secret" to "wrong", "grant_type" to "authorization_code", "code" to second, "code_verifier" to verifier, "redirect_uri" to callback)), "application/x-www-form-urlencoded")
        assertTrue(denied.statusCode() in setOf(400, 401))
        assertEquals(400, call("GET", authorizationUrl(client) + "&resource=https%3A%2F%2Fevil.example").statusCode())
        val loginWithoutCsrf = call("POST", "/mcp/oauth/login", form(mapOf("username" to account.email!!, "password" to PASSWORD)), "application/x-www-form-urlencoded")
        assertEquals(403, loginWithoutCsrf.statusCode())
        val invalidRedirect = call("GET", authorizationUrl(client).replace(encode(callback), encode("https://evil.example/callback")))
        assertFalse(invalidRedirect.headers().firstValue("Location").orElse("").startsWith("https://evil.example"))
    }

    @Test fun `deleted suspended changed-password expired and unrelated tokens cannot access MCP`() {
        val client = register(); val account = account(); val tokens = body(exchange(client, authorize(client, account)))
        val access = tokens["access_token"].asString()
        assertEquals(200, mcp(access).statusCode())
        accounts.save(account.copy(credentialVersion = account.credentialVersion + 1))
        assertEquals(401, mcp(access).statusCode())
        accounts.save(account.copy(status = AccountStatus.SUSPENDED))
        assertEquals(401, mcp(access).statusCode())
        accounts.save(account.copy(status = AccountStatus.DEACTIVATED))
        assertEquals(401, mcp(access).statusCode())
        accounts.save(account)
        jdbc.update("update oauth2_authorization set access_token_issued_at = now() - interval '11 minutes', access_token_expires_at = now() - interval '1 second' where access_token_value=?", access)
        assertEquals(401, mcp(access).statusCode())
        assertEquals(401, mcp("unrelated_" + "x".repeat(40)).statusCode())
        accounts.save(account.copy(status = AccountStatus.DEACTIVATED))
        assertEquals(200, call("POST", "/oauth2/revoke", form(credentials(client) + ("token" to access)), "application/x-www-form-urlencoded").statusCode())
    }

    @Test fun `authorization codes are single-use even during concurrent exchanges`() {
        val client = register(); val code = authorize(client, account())
        val responses = List(2) { CompletableFuture.supplyAsync { exchange(client, code) } }.map { it.join().statusCode() }
        assertEquals(listOf(200, 400), responses.sorted())
    }

    @Test fun `concurrent refresh replay cannot bypass locking with unrelated parameters`() {
        val client = register(); val tokens = body(exchange(client, authorize(client, account())))
        val refresh = tokens["refresh_token"].asString()
        val responses = List(2) { CompletableFuture.supplyAsync {
            token(client, mapOf("grant_type" to "refresh_token", "refresh_token" to refresh, "code" to "unrelated-code", "token" to "unrelated-token"))
        } }.map { it.join().statusCode() }
        assertEquals(listOf(200, 400), responses.sorted())
    }

    @Test fun `declining consent grants nothing and missing PKCE or excess scopes are rejected`() {
        val client = register(); val account = account()
        for (previouslyApproved in listOf(false, true)) {
            if (previouslyApproved) authorize(client, account)
            val consent = beginConsent(client, account)
            val denied = call("POST", "/oauth2/authorize", form(mapOf("client_id" to client["client_id"].asString(), "state" to input(consent.body(), "state"))), "application/x-www-form-urlencoded")
            assertEquals(302, denied.statusCode())
            val location = denied.headers().firstValue("Location").orElse("")
            assertContains(location, "error=access_denied"); assertContains(location, "iss="); assertFalse(location.contains("code="))
        }
        val missingProof = authorizationUrl(client).replace(Regex("&code_challenge=[^&]+"), "").replace("&code_challenge_method=S256", "")
        val missing = call("GET", missingProof)
        assertTrue(missing.statusCode() in setOf(302, 400)); assertFalse(missing.headers().firstValue("Location").orElse("").contains("code="))
        assertEquals(400, call("GET", authorizationUrl(client).replace("code_challenge_method=S256", "code_challenge_method=plain")).statusCode())
        assertEquals(400, call("GET", authorizationUrl(client).replace("&code_challenge_method=S256", "")).statusCode())
        val scope = call("GET", authorizationUrl(client).replace(encode(MCP_READ_SCOPE), "administrator"))
        assertContains(scope.headers().firstValue("Location").orElse(""), "error=invalid_scope")
        assertEquals(0L, jdbc.queryForObject("select count(*) from oauth2_authorization where registered_client_id in (select id from oauth2_registered_client where client_id=?) and access_token_value is not null", Long::class.java, client["client_id"].asString()))
    }

    private fun register(): JsonNode = body(call("POST", "/oauth2/register", json.writeValueAsString(mapOf(
        "redirect_uris" to listOf(callback), "token_endpoint_auth_method" to "client_secret_post",
    )), "application/json"), 201)

    private fun account(): Account {
        val now = Instant.now()
        return accounts.save(Account(UUID.randomUUID(), "mcp-${UUID.randomUUID()}@example.test", null, passwords.hash(PASSWORD),
            AccountStatus.ACTIVE, setOf(AccountRole.CUSTOMER), true, false, 1, now, now))
    }

    private fun authorize(client: JsonNode, account: Account): String {
        val consent = beginConsent(client, account)
        val approved = call("POST", "/oauth2/authorize", form(mapOf("client_id" to client["client_id"].asString(), "state" to input(consent.body(), "state"), "scope" to MCP_READ_SCOPE)), "application/x-www-form-urlencoded")
        assertEquals(302, approved.statusCode(), "Consent must redirect to registered callback")
        val location = URI(approved.headers().firstValue("Location").orElseThrow())
        assertEquals(URI(callback).host, location.host)
        val query = location.rawQuery.split('&').associate { it.substringBefore('=') to URLDecoder.decode(it.substringAfter('='), Charsets.UTF_8) }
        assertEquals("https://lenny.tera.et", query["iss"])
        return assertNotNull(query["code"], "Authorization code must be issued")
    }

    private fun beginConsent(client: JsonNode, account: Account): HttpResponse<String> {
        val path = authorizationUrl(client)
        var redirect = call("GET", path)
        assertEquals(302, redirect.statusCode())
        if (URI(redirect.headers().firstValue("Location").orElseThrow()).path == "/mcp/oauth/login") {
            val login = call("GET", "/mcp/oauth/login")
            val csrf = input(login.body(), "_csrf")
            val signedIn = call("POST", "/mcp/oauth/login", form(mapOf("username" to account.email!!, "password" to PASSWORD, "_csrf" to csrf)), "application/x-www-form-urlencoded")
            assertEquals(302, signedIn.statusCode())
            val resume = URI(signedIn.headers().firstValue("Location").orElseThrow())
            assertEquals("/oauth2/authorize", resume.path)
            redirect = call("GET", resume.rawPath + (resume.rawQuery?.let { "?$it" } ?: ""))
        }
        assertEquals(302, redirect.statusCode())
        val consentPath = URI(redirect.headers().firstValue("Location").orElseThrow())
        assertEquals("/mcp/oauth/consent", consentPath.path)
        val consent = call("GET", consentPath.rawPath + "?" + consentPath.rawQuery)
        assertEquals(200, consent.statusCode(), "Consent page must render")
        assertContains(consent.body(), "Allow read-only access")
        assertContains(consent.body(), "Decline")
        assertFalse(consent.body().contains("<script"))
        assertContains(consent.headers().firstValue("Content-Security-Policy").orElse(""), "form-action 'self' https://oauth-redirect.googleusercontent.com")
        val formPolicy = consent.headers().firstValue("Content-Security-Policy").orElseThrow().split(';').first { it.trim().startsWith("form-action ") }
        for (host in listOf("myaccount.google.com", "accounts.google.com", "gemini.google.com")) assertContains(formPolicy, "https://$host")
        assertFalse(formPolicy.contains('*'), "Google redirect support must not permit arbitrary form destinations")
        return consent
    }

    private fun authorizationUrl(client: JsonNode): String {
        val challenge = Base64.getUrlEncoder().withoutPadding().encodeToString(MessageDigest.getInstance("SHA-256").digest(verifier.toByteArray()))
        return "/oauth2/authorize?" + form(mapOf("client_id" to client["client_id"].asString(), "response_type" to "code", "redirect_uri" to callback, "scope" to MCP_READ_SCOPE, "state" to UUID.randomUUID().toString(), "code_challenge" to challenge, "code_challenge_method" to "S256", "resource" to resource))
    }
    private fun exchange(client: JsonNode, code: String, proof: String = verifier) = token(client, mapOf("grant_type" to "authorization_code", "code" to code, "code_verifier" to proof, "redirect_uri" to callback, "resource" to resource))
    private fun token(client: JsonNode, values: Map<String, String>) = call("POST", "/oauth2/token", form(credentials(client) + values), "application/x-www-form-urlencoded")
    private fun credentials(client: JsonNode) = mapOf("client_id" to client["client_id"].asString(), "client_secret" to client["client_secret"].asString())
    private fun mcp(token: String) = call("POST", "/api/v1/mcp", """{"jsonrpc":"2.0","id":1,"method":"tools/list"}""", "application/json", token)
    private fun input(html: String, name: String): String {
        val tag = Regex("<input\\b[^>]*>").findAll(html).map { it.value }.first { Regex("name=[\"']${Regex.escape(name)}[\"']").containsMatchIn(it) }
        return Regex("value=[\"']([^\"']*)[\"']").find(tag)!!.groupValues[1]
    }
    private fun body(response: HttpResponse<String>, status: Int = 200): JsonNode { assertEquals(status, response.statusCode()); return json.readTree(response.body()) }
    private fun form(fields: Map<String, String>) = fields.entries.joinToString("&") { encode(it.key) + "=" + encode(it.value) }
    private fun encode(value: String) = URLEncoder.encode(value, Charsets.UTF_8)
    private fun call(method: String, path: String, body: String? = null, type: String? = null, token: String? = null, headers: Map<String, String> = emptyMap()): HttpResponse<String> {
        val builder = HttpRequest.newBuilder(URI("http://127.0.0.1:$port$path"))
        type?.let { builder.header("Content-Type", it) }; token?.let { builder.header("Authorization", "Bearer $it") }
        headers.forEach { (name, value) -> builder.header(name, value) }
        builder.method(method, body?.let(HttpRequest.BodyPublishers::ofString) ?: HttpRequest.BodyPublishers.noBody())
        return browser.send(builder.build(), HttpResponse.BodyHandlers.ofString())
    }

    companion object {
        private const val PASSWORD = "Mcp-Test-Only-8!"
        @Container @ServiceConnection @JvmStatic val postgres = PostgreSQLContainer("postgres:17-alpine")
        private val upstream = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
            createContext("/mcp") { exchange ->
                check(exchange.requestHeaders["Authorization"] == null)
                exchange.requestBody.readAllBytes()
                val response = """{"jsonrpc":"2.0","id":1,"result":{"tools":[]}}""".toByteArray()
                exchange.responseHeaders.set("Content-Type", "application/json")
                exchange.sendResponseHeaders(200, response.size.toLong()); exchange.responseBody.use { it.write(response) }
            }; start()
        }
        @JvmStatic @DynamicPropertySource fun properties(registry: DynamicPropertyRegistry) {
            registry.add("platform.mcp.upstream") { "http://127.0.0.1:${upstream.address.port}/mcp" }
        }
    }
}
