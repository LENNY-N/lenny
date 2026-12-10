package com.skilledservices.platform.security

import com.skilledservices.platform.identity.domain.*
import com.skilledservices.platform.shared.validPdfDocument
import org.junit.jupiter.api.*
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.test.context.TestComponent
import org.springframework.boot.test.web.server.LocalServerPort
import org.springframework.boot.testcontainers.service.connection.ServiceConnection
import org.springframework.context.annotation.Import
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.test.context.bean.override.mockito.MockitoBean
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.RestController
import org.testcontainers.junit.jupiter.Container
import org.testcontainers.junit.jupiter.Testcontainers
import org.testcontainers.postgresql.PostgreSQLContainer
import tools.jackson.databind.JsonNode
import tools.jackson.databind.ObjectMapper
import java.net.URI
import java.net.URLEncoder
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.DayOfWeek
import java.time.ZoneId
import java.util.UUID
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import kotlin.test.*

/** Real HTTP sockets + the complete application + disposable PostgreSQL; no production writes. */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = [
    "platform.protected-storage.local-root=build/test-protected-security-e2e",
    "platform.request-protection.login-limit=8",
    "platform.request-protection.trusted-proxy-cidrs=192.0.2.1/32",
    "platform.email-verification.brevo.api-key=",
])
@Testcontainers
@TestMethodOrder(MethodOrderer.OrderAnnotation::class)
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@Import(SecurityFaultProbe::class)
class BackendSecurityE2ETest {
    @LocalServerPort private var port = 0
    @Autowired private lateinit var json: ObjectMapper
    @Autowired private lateinit var jdbc: JdbcTemplate
    @Autowired private lateinit var accounts: AccountStore
    @Autowired private lateinit var passwords: PasswordHashPort
    @Autowired private lateinit var tokens: AccessTokenPort
    @MockitoBean private lateinit var sms: PhoneOtpDeliveryPort
    private val http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).version(HttpClient.Version.HTTP_1_1).build()
    private lateinit var customer: JsonNode
    private lateinit var provider: JsonNode
    private lateinit var stranger: JsonNode
    private lateinit var adminToken: String
    private lateinit var attachmentPath: String

    @Test @Order(1)
    fun `existing marketplace and administration workflows work over real HTTP`() {
        val health = call("GET", "/api/v1/health")
        assertEquals(200, health.statusCode())
        assertEquals("nosniff", health.headers().firstValue("X-Content-Type-Options").orElse(""))
        assertContains(health.headers().firstValue("Content-Security-Policy").orElse(""), "default-src 'none'")
        assertEquals("no-referrer", health.headers().firstValue("Referrer-Policy").orElse(""))
        customer = register("customers"); provider = register("service-providers"); stranger = register("customers")
        val customerId = customer["user"]["id"].asString()
        val providerId = provider["user"]["id"].asString()
        val customerToken = customer["accessToken"].asString()
        val providerToken = provider["accessToken"].asString()
        assertEquals(1, customer["user"]["roles"].size().toInt())
        assertEquals("CUSTOMER", customer["user"]["roles"][0].asString())
        assertEquals(403, call("GET", "/api/v1/admin/accounts", token = customerToken).statusCode())
        assertEquals(401, call("GET", "/api/v1/me").statusCode())
        assertEquals(401, call("GET", "/api/v1/providers/me/profile").statusCode())
        val now = Instant.now()
        val admin = accounts.save(Account(UUID.randomUUID(), "audit-admin@example.test", null, passwords.hash(PASSWORD),
            AccountStatus.ACTIVE, setOf(AccountRole.ADMIN), true, false, 1, now, now))
        adminToken = tokens.issue(admin, UUID.randomUUID(), now).value
        // Test fixtures model already-verified users. Email/SMS delivery and paid transactions are
        // covered by their existing integration suites; this test never contacts a real provider.
        jdbc.update("update accounts set email_verified=true,phone_verified=true where id in (?,?)", UUID.fromString(customerId), UUID.fromString(providerId))
        jdbc.update("update marketplace_verifications set status='APPROVED',submitted_at=now(),reviewed_at=now(),reviewer_admin_id=?,decision_note='Approved e2e fixture',updated_at=now() where account_id in (?,?)", admin.id, UUID.fromString(customerId), UUID.fromString(providerId))

        val category = body(call("POST", "/api/v1/admin/categories", """{"nameEn":"Security e2e plumbing","nameAm":"የቧንቧ ሥራ"}""", adminToken))["id"].asString()
        val child = body(call("POST", "/api/v1/admin/categories", """{"parentId":"$category","nameEn":"Security leak repair","nameAm":"ጥገና"}""", adminToken))["id"].asString()
        assertEquals(200, call("GET", "/api/v1/categories").statusCode())
        body(call("PUT", "/api/v1/customers/me/profile", """{"fullName":"Audit Customer","email":"${customer["user"]["email"].asString()}","phone":null,"serviceAreaId":"bole","preferredLanguage":"en","dateOfBirth":"1990-01-01","gender":"FEMALE"}""", customerToken))
        body(call("PUT", "/api/v1/providers/me/profile", """{"fullName":"Audit Provider","email":"${provider["user"]["email"].asString()}","phone":null,"professionalDescription":"Experienced professional offering plumbing maintenance","skills":["Plumbing"],"experienceYears":5,"serviceArea":"Bole","pricingSummary":"From ETB 500","dateOfBirth":"1990-01-01","gender":"MALE"}""", providerToken))
        body(call("PUT", "/api/v1/providers/me/categories", """{"categoryIds":["$child"]}""", providerToken))
        val ranges = DayOfWeek.entries.joinToString(",") { """{"dayOfWeek":"$it","startTime":"08:00:00","endTime":"18:00:00"}""" }
        body(call("PUT", "/api/v1/providers/me/availability", """{"available":true,"ranges":[$ranges]}""", providerToken))
        val date = LocalDate.now(ZoneId.of("Africa/Addis_Ababa")).plusDays(7)
        val request = body(call("POST", "/api/v1/customers/me/requests", """{"type":"DIRECT_INVITATION","categoryId":"$child","providerId":"$providerId","title":"Repair kitchen sink","description":"Kitchen sink needs professional leak repair","generalArea":"Bole","exactLocation":"Private e2e address","preferredDate":"$date","preferredStartTime":"09:00:00","preferredEndTime":"10:00:00"}""", customerToken))
        val requestId = request["id"].asString()
        attachmentPath = "/api/v1/customers/me/requests/$requestId/attachments"
        val ordinaryPdf = validPdfDocument()
        val attachment = body(upload(attachmentPath, ordinaryPdf, customerToken))
        val downloadPath = "/api/v1/requests/attachments/${attachment["id"].asString()}/content"
        val download = call("GET", downloadPath, token = customerToken)
        assertEquals(200, download.statusCode()); assertContentEquals(ordinaryPdf, download.body())
        assertEquals(403, call("GET", downloadPath, token = stranger["accessToken"].asString()).statusCode())
        assertEquals(400, upload(attachmentPath, "%PDF-1.4\n%%EOF".encodeToByteArray(), customerToken).statusCode())
        val invitation = body(call("GET", "/api/v1/providers/me/invitations", token = providerToken))["items"].first()["invitationId"].asString()
        body(call("POST", "/api/v1/providers/me/invitations/$invitation/accept", "{}", providerToken))
        val proposal = body(call("POST", "/api/v1/providers/me/requests/$requestId/proposals", """{"proposedPrice":500,"expectedTimeline":"One hour","providerMessage":"I can complete this repair professionally"}""", providerToken))["id"].asString()
        val booking = body(call("POST", "/api/v1/customers/me/proposals/$proposal/accept", """{"scheduledStart":"${date}T09:00:00+03:00","scheduledEnd":"${date}T10:00:00+03:00"}""", customerToken))["id"].asString()
        assertEquals(403, call("GET", "/api/v1/customers/me/bookings/$booking", token = stranger["accessToken"].asString()).statusCode())
        val conversation = body(call("POST", "/api/v1/me/conversations", """{"bookingId":"$booking"}""", customerToken), 201)["id"].asString()
        body(call("POST", "/api/v1/me/conversations/$conversation/messages", """{"body":"Please bring the necessary tools.","clientMessageId":"${UUID.randomUUID()}"}""", customerToken), 201)
        assertEquals(403, call("GET", "/api/v1/me/conversations/$conversation/messages", token = stranger["accessToken"].asString()).statusCode())
        body(call("POST", "/api/v1/providers/me/bookings/$booking/start", "{}", providerToken))
        body(call("POST", "/api/v1/providers/me/bookings/$booking/report-complete", "{}", providerToken))
        val complete = body(call("POST", "/api/v1/customers/me/bookings/$booking/confirm-completion", "{}", customerToken))
        assertEquals("COMPLETED", complete["status"].asString())
        body(call("POST", "/api/v1/customers/me/bookings/$booking/provider-feedback", """{"rating":5,"comment":"Professional and reliable service."}""", customerToken), 201)
        body(call("GET", "/api/v1/admin/dashboard", token = adminToken))
        val query = URLEncoder.encode("zzsecuritynomatch' OR 1=1 --", Charsets.UTF_8)
        val directory = body(call("GET", "/api/v1/admin/accounts?search=$query", token = adminToken))
        assertEquals(0, directory["items"].size().toInt())

        val login = body(call("POST", "/api/v1/auth/login", """{"email":"${customer["user"]["email"].asString()}","password":"$PASSWORD"}"""))
        val refresh = body(call("POST", "/api/v1/auth/refresh", """{"refreshToken":"${login["refreshToken"].asString()}"}"""))
        assertEquals(401, call("POST", "/api/v1/auth/refresh", """{"refreshToken":"${login["refreshToken"].asString()}"}""").statusCode())
        assertEquals(204, call("POST", "/api/v1/auth/logout", "{}", refresh["accessToken"].asString()).statusCode())
        assertEquals(401, call("POST", "/api/v1/auth/refresh", """{"refreshToken":"${refresh["refreshToken"].asString()}"}""").statusCode())
        assertEquals(204, call("DELETE", "/api/v1/admin/accounts/${stranger["user"]["id"].asString()}", token = adminToken).statusCode())
        assertEquals(401, call("GET", "/api/v1/me", token = stranger["accessToken"].asString()).statusCode())
    }

    @Test @Order(2)
    fun `bad parameters CORS and internal failures have safe recoverable responses`() {
        val token = customer["accessToken"].asString()
        assertEquals(400, call("GET", "/api/v1/customers/me/requests/not-a-uuid", token = token).statusCode())
        assertEquals(400, call("POST", "/api/v1/auth/login", "{broken").statusCode())
        val failure = call("GET", "/api/v1/security-test/failure", token = token)
        assertEquals(500, failure.statusCode()); assertFalse(failure.body().decodeToString().contains("private-diagnostic"))
        val error = json.readTree(failure.body())
        assertEquals(failure.headers().firstValue("X-Correlation-ID").orElse(""), error["requestId"].asString())
        assertEquals(200, call("GET", "/api/v1/health").statusCode())
        for ((origin, status) in listOf("http://localhost:5173" to 200, "https://evil.example" to 403)) {
            val response = call("OPTIONS", "/api/v1/me", headers = mapOf("Origin" to origin,"Access-Control-Request-Method" to "GET","Access-Control-Request-Headers" to "Authorization"))
            assertEquals(status, response.statusCode())
        }
        assertEquals(401, call("GET", "/api/v1/me", token = "not-a-valid-token").statusCode())
        assertEquals(200, call("GET", "/v3/api-docs").statusCode())
    }

    @Test @Order(3)
    fun `oversized JSON is rejected even without a content length and normal requests still work`() {
        val body = ("{\"padding\":\"" + "x".repeat(262_145) + "\"}").encodeToByteArray()
        for (chunked in listOf(false,true)) {
            val publisher = if(chunked) HttpRequest.BodyPublishers.ofInputStream { ByteArrayInputStream(body) } else HttpRequest.BodyPublishers.ofByteArray(body)
            val request = HttpRequest.newBuilder(uri("/api/v1/auth/register/customers")).timeout(Duration.ofSeconds(10)).header("Content-Type","application/JSON").POST(publisher).build()
            val response = http.send(request,HttpResponse.BodyHandlers.ofByteArray())
            assertEquals(413,response.statusCode())
        }
        assertEquals(200,call("GET","/api/v1/me",token=customer["accessToken"].asString()).statusCode())
    }

    @Test @Order(4)
    fun `changing user agent cannot bypass the phone OTP client quota`() {
        repeat(6) { index ->
            val response = call("POST", "/api/v1/auth/phone/otp", """{"phone":"+25192311000$index"}""", headers=mapOf("User-Agent" to "changed-$index", "X-Forwarded-For" to "198.51.100.$index"))
            assertEquals(if(index<5)202 else 429,response.statusCode())
        }
    }

    @Test @Order(5)
    fun `credential stuffing is throttled and spoofed proxy headers cannot reset a direct client quota`() {
        var limited = false
        repeat(10) {
            val response=call("POST","/api/v1/auth/login","""{"email":"missing@example.test","password":"wrong-password"}""")
            assertTrue(response.statusCode() in listOf(401,429))
            if(response.statusCode()==429){limited=true;assertNotNull(response.headers().firstValue("Retry-After").orElse(null))}
        }
        assertTrue(limited)
        for(index in 1..3) {
            val response=call("POST","/api/v1/auth/login","""{"email":"missing@example.test","password":"wrong-password"}""",headers=mapOf("Forwarded" to "for=198.51.100.$index;proto=https", "X-Forwarded-For" to "203.0.113.$index", "User-Agent" to "rotated-$index"))
            assertEquals(429,response.statusCode())
        }
        assertEquals(200,call("GET","/api/v1/me",token=customer["accessToken"].asString()).statusCode())
    }

    private fun register(role: String): JsonNode = body(call("POST", "/api/v1/auth/register/$role",
        """{"email":"e2e-${UUID.randomUUID()}@example.test","password":"$PASSWORD","roles":["ADMIN"]}"""),201)
    private fun uri(path: String) = URI("http://localhost:$port$path")
    private fun call(method: String, path: String, payload: String? = null, token: String? = null, headers: Map<String,String> = emptyMap()): HttpResponse<ByteArray> {
        val request = HttpRequest.newBuilder(uri(path)).timeout(Duration.ofSeconds(20))
        if(payload!=null)request.header("Content-Type","application/json")
        token?.let { request.header("Authorization","Bearer $it") }; headers.forEach(request::header)
        request.method(method,payload?.let(HttpRequest.BodyPublishers::ofString)?:HttpRequest.BodyPublishers.noBody())
        return http.send(request.build(),HttpResponse.BodyHandlers.ofByteArray())
    }
    private fun body(response: HttpResponse<ByteArray>, expected: Int = 200): JsonNode {
        assertEquals(expected,response.statusCode(),response.body().decodeToString())
        return json.readTree(response.body())
    }
    private fun upload(path: String, content: ByteArray, token: String): HttpResponse<ByteArray> {
        val boundary = "audit-${UUID.randomUUID()}"
        val payload = ByteArrayOutputStream().apply {
            write("--$boundary\r\nContent-Disposition: form-data; name=\"file\"; filename=\"document.pdf\"\r\nContent-Type: application/pdf\r\n\r\n".encodeToByteArray())
            write(content);write("\r\n--$boundary--\r\n".encodeToByteArray())
        }.toByteArray()
        val request = HttpRequest.newBuilder(uri(path)).timeout(Duration.ofSeconds(20)).header("Authorization","Bearer $token")
            .header("Content-Type","multipart/form-data; boundary=$boundary").POST(HttpRequest.BodyPublishers.ofByteArray(payload)).build()
        return http.send(request,HttpResponse.BodyHandlers.ofByteArray())
    }
    companion object {
        private const val PASSWORD = "e2e-only-strong-password"
        @Container @ServiceConnection @JvmStatic val postgres = PostgreSQLContainer("postgres:17-alpine")
    }
}

@TestComponent
@RestController
class SecurityFaultProbe {
    @GetMapping("/api/v1/security-test/failure")
    fun fail(): String = throw IllegalStateException("private-diagnostic-with-sensitive-data")
}
