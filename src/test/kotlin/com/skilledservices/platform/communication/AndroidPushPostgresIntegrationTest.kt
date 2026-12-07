package com.skilledservices.platform.communication

import com.skilledservices.platform.communication.application.PushDelivery
import com.skilledservices.platform.communication.application.PushGateway
import com.skilledservices.platform.communication.application.PushNotifications
import com.skilledservices.platform.communication.application.PushResult
import com.skilledservices.platform.identity.application.AuthResult
import com.skilledservices.platform.identity.application.AuthService
import com.skilledservices.platform.identity.application.ClientContext
import com.skilledservices.platform.identity.application.LoginCommand
import com.skilledservices.platform.identity.domain.PasswordHashPort
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.test.context.TestConfiguration
import org.springframework.boot.testcontainers.service.connection.ServiceConnection
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Primary
import org.springframework.http.MediaType
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.test.web.servlet.MockHttpServletRequestDsl
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.delete
import org.springframework.test.web.servlet.get
import org.springframework.test.web.servlet.post
import org.springframework.test.web.servlet.put
import org.testcontainers.junit.jupiter.Container
import org.testcontainers.junit.jupiter.Testcontainers
import org.testcontainers.postgresql.PostgreSQLContainer
import java.time.LocalDate
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.test.assertEquals

@SpringBootTest(properties = ["platform.push.enabled=true", "platform.push.project-id=lenny-test"])
@AutoConfigureMockMvc
@Testcontainers
class AndroidPushPostgresIntegrationTest {
    @Autowired private lateinit var mvc: MockMvc
    @Autowired private lateinit var jdbc: JdbcTemplate
    @Autowired private lateinit var auth: AuthService
    @Autowired private lateinit var passwords: PasswordHashPort
    @Autowired private lateinit var push: PushNotifications
    @Autowired private lateinit var gateway: RecordingPushGateway

    @Test
    fun `chat pushes target the recipient and follow session rotation and logout`() {
        val customer = account("CUSTOMER")
        val signedInProvider = account("SERVICE_PROVIDER")
        val unrelated = account("CUSTOMER")
        val recipientDevice = installationId()
        val unrelatedDevice = installationId()
        register(unrelated, unrelatedDevice)
        register(signedInProvider, recipientDevice)
        val provider = auth.refresh(signedInProvider.refreshToken, ClientContext(null, null))
        mvc.put(DEVICE) {
            bearer(signedInProvider)
            json(registration(signedInProvider, recipientDevice))
        }.andExpect { status { isUnauthorized() } }

        val conversation = conversation(customer.account.id, provider.account.id)
        val clientId = UUID.randomUUID()
        repeat(2) { send(customer, conversation, clientId) }
        assertEquals(1, pendingCount(recipientDevice))
        assertEquals(0, pendingCount(unrelatedDevice))
        deliverQueued()
        assertEquals(conversation, gateway.accepted.single { it.key.installationId == recipientDevice }.conversationId)
        assertEquals(0, pendingCount(recipientDevice))

        send(customer, conversation)
        mvc.post("/api/v1/auth/logout") { bearer(provider) }.andExpect { status { isNoContent() } }
        deliverQueued()
        assertEquals(1, gateway.accepted.count { it.key.installationId == recipientDevice })
        assertEquals(0, pendingCount(recipientDevice))
    }

    @Test
    fun `registrations reject cross-account or wrong-project clients and can be removed`() {
        val user = account("CUSTOMER")
        val other = account("CUSTOMER")
        val installation = installationId()
        mvc.put(DEVICE) { json(registration(user, installation)) }.andExpect { status { isUnauthorized() } }
        mvc.put(DEVICE) {
            bearer(other)
            json(registration(user, installation))
        }.andExpect { status { isForbidden() } }
        mvc.put(DEVICE) {
            bearer(user)
            json(registration(user, installation, "wrong-project"))
        }.andExpect {
            status { isBadRequest() }; jsonPath("$.code") { value("PUSH_PROJECT_MISMATCH") }
        }
        register(user, installation)
        mvc.delete(DEVICE) { bearer(other) }.andExpect { status { isNoContent() } }
        assertEquals(1, registrationCount(installation))
        repeat(2) {
            mvc.delete(DEVICE) { bearer(user) }.andExpect { status { isNoContent() } }
        }
        assertEquals(0, registrationCount(installation))
    }

    @Test
    fun `queued messages respect preference changes and FCM invalidation`() {
        val customer = account("CUSTOMER")
        val provider = account("SERVICE_PROVIDER")
        val installation = installationId()
        val conversation = conversation(customer.account.id, provider.account.id)
        register(provider, installation)
        send(customer, conversation)
        mvc.put("/api/v1/me/preferences") {
            bearer(provider)
            json("""{"preferredLanguage":"EN","communicationNotificationsEnabled":false}""")
        }.andExpect { status { isOk() } }
        deliverQueued()
        assertEquals(0, gateway.accepted.count { it.key.installationId == installation })
        assertEquals(0, pendingCount(installation))
        mvc.put("/api/v1/me/preferences") {
            bearer(provider)
            json("""{"preferredLanguage":"EN","communicationNotificationsEnabled":true}""")
        }.andExpect { status { isOk() } }
        gateway.nextResult = PushResult.RETRY
        send(customer, conversation)
        deliverQueued()
        assertEquals(1, pendingCount(installation))
        jdbc.update("update push_deliveries set next_attempt_at = now() where installation_id = ?", installation)
        gateway.nextResult = PushResult.UNREGISTERED
        deliverQueued()
        assertEquals(0, pendingCount(installation))
        assertEquals(0, registrationCount(installation))
        gateway.nextResult = PushResult.ACCEPTED
        assertEquals(0, gateway.accepted.count { it.key.installationId == installation })
    }

    private fun deliverQueued() {
        gateway.available = true
        push.refreshHealth()
        mvc.get("/api/v1/health/push").andExpect {
            status { isOk() }; jsonPath("$.status") { value("UP") }
        }
        push.deliver()
        gateway.available = false
        push.refreshHealth()
    }

    private fun register(account: AuthResult, installation: String) {
        mvc.put(DEVICE) {
            bearer(account)
            json(registration(account, installation))
        }.andExpect { status { isNoContent() } }
    }

    private fun registration(account: AuthResult, installation: String, project: String = "lenny-test") =
        """{"accountId":"${account.account.id}","installationId":"$installation","projectId":"$project"}"""

    private fun send(sender: AuthResult, conversation: UUID, clientId: UUID = UUID.randomUUID()) {
        mvc.post("/api/v1/me/conversations/$conversation/messages") {
            bearer(sender)
            json("""{"body":"Please bring the standard tools.","clientMessageId":"$clientId"}""")
        }.andExpect { status { isCreated() } }
    }

    private fun account(role: String): AuthResult {
        val id = UUID.randomUUID()
        val email = "$id@example.test"
        val password = "LocalPushTest!12345"
        jdbc.update(
            """insert into accounts(id,email,password_hash,status,email_verified,created_at,updated_at)
                values (?,?,?,'ACTIVE',true,now(),now())""",
            id, email, passwords.hash(password),
        )
        jdbc.update("insert into account_roles(account_id,role) values (?,?)", id, role)
        return auth.login(LoginCommand(email, password), ClientContext(null, null))
    }

    private fun conversation(customer: UUID, provider: UUID): UUID {
        val request = UUID.randomUUID()
        val id = UUID.randomUUID()
        val category = UUID.fromString("10000000-0000-4000-8000-000000000001")
        jdbc.update(
            """insert into service_requests(id,customer_id,request_type,status,category_id,provider_id,description,
                general_area,exact_location,preferred_date,created_at,updated_at)
                values (?,?,'DIRECT_INVITATION','OPEN',?,?,'Push fixture','Bole','Test address',?,now(),now())""",
            request, customer, category, provider, LocalDate.now().plusDays(2),
        )
        jdbc.update(
            """insert into conversations(id,request_id,customer_id,provider_id,state,created_at,last_activity_at)
                values (?,?,?,?,'ACTIVE',now(),now())""", id, request, customer, provider,
        )
        return id
    }

    private fun pendingCount(id: String) =
        jdbc.queryForObject("select count(*) from push_deliveries where installation_id=?", Int::class.java, id)

    private fun registrationCount(id: String) =
        jdbc.queryForObject("select count(*) from push_devices where installation_id=?", Int::class.java, id)

    private fun installationId() = UUID.randomUUID().toString().replace("-", "").take(22)
    private fun MockHttpServletRequestDsl.bearer(account: AuthResult) = header("Authorization", "Bearer ${account.accessToken}")
    private fun MockHttpServletRequestDsl.json(value: String) {
        contentType = MediaType.APPLICATION_JSON
        content = value
    }

    @TestConfiguration
    class Config {
        @Bean @Primary fun recordingPushGateway() = RecordingPushGateway()
    }

    class RecordingPushGateway : PushGateway {
        @Volatile var available = false
        @Volatile var nextResult = PushResult.ACCEPTED
        val accepted = CopyOnWriteArrayList<PushDelivery>()
        override fun validate() = available
        override fun send(delivery: PushDelivery): PushResult =
            nextResult.also { if (it == PushResult.ACCEPTED) accepted += delivery }
    }

    companion object {
        const val DEVICE = "/api/v1/me/push/device"
        @Container @ServiceConnection @JvmStatic val postgres = PostgreSQLContainer("postgres:17-alpine")
    }
}
