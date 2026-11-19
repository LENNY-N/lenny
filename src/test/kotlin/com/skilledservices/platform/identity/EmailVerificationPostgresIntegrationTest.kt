package com.skilledservices.platform.identity

import com.jayway.jsonpath.JsonPath
import com.skilledservices.platform.identity.domain.Account
import com.skilledservices.platform.identity.domain.AccountRole
import com.skilledservices.platform.identity.domain.AccountStatus
import com.skilledservices.platform.identity.domain.AccountStore
import com.skilledservices.platform.identity.domain.EmailVerificationDeliveryPort
import com.skilledservices.platform.identity.domain.PasswordHashPort
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.test.context.TestConfiguration
import org.springframework.boot.testcontainers.service.connection.ServiceConnection
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Import
import org.springframework.context.annotation.Primary
import org.springframework.beans.factory.annotation.Value
import org.springframework.http.MediaType
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.get
import org.springframework.test.web.servlet.post
import org.testcontainers.junit.jupiter.Container
import org.testcontainers.junit.jupiter.Testcontainers
import org.testcontainers.postgresql.PostgreSQLContainer
import java.time.Clock
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals

@SpringBootTest
@AutoConfigureMockMvc
@Testcontainers
@Import(EmailVerificationPostgresIntegrationTest.EmailDeliveryTestConfiguration::class)
class EmailVerificationPostgresIntegrationTest {
    @Autowired lateinit var mockMvc: MockMvc
    @Autowired lateinit var delivery: CapturingEmailVerificationDelivery
    @Autowired lateinit var jdbc: JdbcTemplate
    @Autowired lateinit var accounts: AccountStore
    @Autowired lateinit var passwords: PasswordHashPort
    @Autowired lateinit var clock: Clock
    @Value("\${spring.mail.port}") var smtpPort: Int = 0
    @Value("\${spring.mail.properties.mail.smtp.auth}") var smtpAuth: Boolean = false
    @Value("\${spring.mail.properties.mail.smtp.starttls.enable}") var smtpStartTls: Boolean = false

    @BeforeEach
    fun resetDelivery() = delivery.reset()

    @Test
    fun `email registration delivers a hashed single-use token and verified login succeeds`() {
        assertEquals(2587, smtpPort)
        assertEquals(true, smtpAuth)
        assertEquals(true, smtpStartTls)
        val email = "verify-${UUID.randomUUID()}@example.test"
        val registration = register(email)
        val accountId = UUID.fromString(JsonPath.read(registration, "$.user.id"))
        val token = delivery.latestToken(email)
        val challengeId = UUID.fromString(token.substringBefore('.'))
        val storedHash = jdbc.queryForObject(
            "select token_hash from email_verification_challenges where id = ?",
            String::class.java,
            challengeId,
        )
        assertNotEquals(token, storedHash)
        assertEquals(64, storedHash?.length)

        login(email, 401, "identity.email_not_verified")
        mockMvc.post("/api/v1/auth/email/verify") {
            contentType = MediaType.APPLICATION_JSON
            content = """{"token":"not-a-token"}"""
        }.andExpect {
            status { isBadRequest() }
            jsonPath("$.code") { value("identity.email_verification_invalid") }
        }
        mockMvc.get("/api/v1/auth/email/verify") { param("token", token) }
            .andExpect {
                status { isOk() }
                jsonPath("$.emailVerified") { value(true) }
                jsonPath("$.phoneVerified") { value(false) }
            }
        assertEquals(true, accounts.findById(accountId)?.emailVerified)
        login(email, 200)
        val deliveriesBeforeResend = delivery.count(email)
        resend(email, 202)
        assertEquals(deliveriesBeforeResend, delivery.count(email))

        mockMvc.post("/api/v1/auth/email/verify") {
            contentType = MediaType.APPLICATION_JSON
            content = """{"token":"$token"}"""
        }.andExpect {
            status { isConflict() }
            jsonPath("$.code") { value("identity.email_verification_used") }
        }
    }

    @Test
    fun `expired email token resend cooldown and hourly rate limits are enforced`() {
        val expiredEmail = "expired-${UUID.randomUUID()}@example.test"
        register(expiredEmail)
        val expiredToken = delivery.latestToken(expiredEmail)
        val expiredId = UUID.fromString(expiredToken.substringBefore('.'))
        jdbc.update(
            """
            update email_verification_challenges
               set created_at = now() - interval '25 hours',
                   expires_at = now() - interval '1 hour'
             where id = ?
            """.trimIndent(),
            expiredId,
        )
        mockMvc.get("/api/v1/auth/email/verify") { param("token", expiredToken) }
            .andExpect {
                status { isGone() }
                jsonPath("$.code") { value("identity.email_verification_expired") }
            }

        val email = "resend-${UUID.randomUUID()}@example.test"
        register(email)
        resend(email, 429, "identity.email_verification_cooldown")
        repeat(4) {
            jdbc.update(
                "update email_verification_challenges set created_at = now() - interval '61 seconds' where id = ?",
                UUID.fromString(delivery.latestToken(email).substringBefore('.')),
            )
            resend(email, 202)
        }
        jdbc.update(
            "update email_verification_challenges set created_at = now() - interval '61 seconds' where id = ?",
            UUID.fromString(delivery.latestToken(email).substringBefore('.')),
        )
        resend(email, 429, "identity.email_verification_rate_limit")

        resend("unknown-${UUID.randomUUID()}@example.test", 202)
    }

    @Test
    fun `legacy unverified password account remains login compatible`() {
        val now = clock.instant()
        val email = "legacy-${UUID.randomUUID()}@example.test"
        accounts.save(
            Account(
                id = UUID.randomUUID(),
                email = email,
                phone = null,
                passwordHash = passwords.hash(PASSWORD),
                status = AccountStatus.ACTIVE,
                roles = setOf(AccountRole.CUSTOMER),
                emailVerified = false,
                phoneVerified = false,
                credentialVersion = 1,
                createdAt = now,
                updatedAt = now,
                emailLoginVerificationRequired = false,
            ),
        )
        login(email, 200)
    }

    private fun register(email: String): String = mockMvc.post("/api/v1/auth/register/customers") {
        contentType = MediaType.APPLICATION_JSON
        content = """{"email":"$email","password":"$PASSWORD"}"""
    }.andExpect {
        status { isCreated() }
        jsonPath("$.user.contactVerification.emailVerified") { value(false) }
    }.andReturn().response.contentAsString

    private fun login(email: String, expectedStatus: Int, expectedCode: String? = null) {
        mockMvc.post("/api/v1/auth/login") {
            contentType = MediaType.APPLICATION_JSON
            content = """{"email":"$email","password":"$PASSWORD"}"""
        }.andExpect {
            status { isEqualTo(expectedStatus) }
            if (expectedCode != null) jsonPath("$.code") { value(expectedCode) }
        }
    }

    private fun resend(email: String, expectedStatus: Int, expectedCode: String? = null) {
        mockMvc.post("/api/v1/auth/email/verification/resend") {
            contentType = MediaType.APPLICATION_JSON
            content = """{"email":"$email"}"""
        }.andExpect {
            status { isEqualTo(expectedStatus) }
            if (expectedCode != null) jsonPath("$.code") { value(expectedCode) }
        }
    }

    @TestConfiguration
    class EmailDeliveryTestConfiguration {
        @Bean @Primary
        fun capturingEmailDelivery() = CapturingEmailVerificationDelivery()
    }

    companion object {
        private const val PASSWORD = "correct-horse-battery-staple"

        @Container @ServiceConnection @JvmStatic
        val postgres = PostgreSQLContainer("postgres:17-alpine")
    }
}

class CapturingEmailVerificationDelivery : EmailVerificationDeliveryPort {
    private val tokens = ConcurrentHashMap<String, MutableList<String>>()

    override fun sendVerificationEmail(email: String, verificationToken: String) {
        tokens.computeIfAbsent(email) { mutableListOf() }.add(verificationToken)
    }

    fun latestToken(email: String): String = requireNotNull(tokens[email]?.lastOrNull())
    fun count(email: String): Int = tokens[email]?.size ?: 0
    fun reset() = tokens.clear()
}
