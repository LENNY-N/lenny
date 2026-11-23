package com.skilledservices.platform.identity

import com.jayway.jsonpath.JsonPath
import com.skilledservices.platform.identity.domain.Account
import com.skilledservices.platform.identity.domain.AccountRole
import com.skilledservices.platform.identity.domain.AccountStatus
import com.skilledservices.platform.identity.domain.AccountStore
import com.skilledservices.platform.identity.domain.EmailVerificationDeliveryPort
import com.skilledservices.platform.identity.domain.EmailVerificationDeliveryUnavailableException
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
import org.springframework.beans.factory.annotation.Qualifier
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor
import org.springframework.http.MediaType
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.post
import org.testcontainers.junit.jupiter.Container
import org.testcontainers.junit.jupiter.Testcontainers
import org.testcontainers.postgresql.PostgreSQLContainer
import java.time.Clock
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.time.Duration
import org.awaitility.Awaitility.await
import kotlin.test.assertFalse
import kotlin.test.assertTrue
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
    @Autowired @Qualifier("emailVerificationResendExecutor")
    lateinit var resendExecutor: ThreadPoolTaskExecutor

    @BeforeEach
    fun resetDelivery() = delivery.reset()

    @Test
    fun `registration sends a hashed five minute OTP and verified login succeeds`() {
        val email = uniqueEmail()
        val registration = register(email)
        val accountId = UUID.fromString(JsonPath.read(registration, "$.user.id"))
        val code = delivery.latestCode(email)
        assertTrue(code.matches(Regex("[0-9]{6}")))
        assertFalse(registration.contains("\"$code\""))
        val storedHash = jdbc.queryForObject(
            "select token_hash from email_verification_challenges where account_id = ?",
            String::class.java,
            accountId,
        )
        assertNotEquals(code, storedHash)
        assertEquals(64, storedHash?.length)
        assertEquals(300, jdbc.queryForObject(
            "select extract(epoch from expires_at - created_at)::integer from email_verification_challenges where account_id = ?",
            Int::class.java,
            accountId,
        ))

        login(email, 401, "identity.email_not_verified")
        verify(email, code, 200)
        assertEquals(true, accounts.findById(accountId)?.emailVerified)
        login(email, 200)
        verify(email, code, 400)
        resend(email)
        assertEquals(1, delivery.count(email))
    }

    @Test
    fun `simultaneous submissions can only consume the code once`() {
        val email = uniqueEmail()
        register(email)
        val code = delivery.latestCode(email)
        Executors.newFixedThreadPool(2).use { executor ->
            val statuses = List(2) {
                executor.submit<Int> { submitCode(email, code).andReturn().response.status }
            }.map { it.get(10, TimeUnit.SECONDS) }
            assertEquals(listOf(200, 400), statuses.sorted())
        }
    }

    @Test
    fun `five failed attempts persist and lock the code`() {
        val email = uniqueEmail()
        register(email)
        val code = delivery.latestCode(email)
        val wrong = code.dropLast(1) + if (code.last() == '0') '1' else '0'
        repeat(5) { verify(email, wrong, 400) }
        verify(email, code, 400)
        assertEquals(5, jdbc.queryForObject(
            "select otp_attempt_count from email_verification_challenges where email = ?",
            Int::class.java,
            email,
        ))
        assertEquals(false, accounts.findByEmail(email)?.emailVerified)
        verify(uniqueEmail(), code, 400)
    }

    @Test
    fun `expired codes fail and resend enforces cooldown and hourly quota without exposing account state`() {
        val email = uniqueEmail()
        register(email)
        resend(email)
        assertEquals(1, delivery.count(email))
        val originalCode = delivery.latestCode(email)
        jdbc.update(
            """
            update email_verification_challenges
               set created_at = now() - interval '5 minutes 1 second',
                   expires_at = now() - interval '1 second'
             where email = ?
            """.trimIndent(),
            email,
        )
        verify(email, originalCode, 400)
        repeat(4) { index ->
            resend(email)
            assertEquals(index + 2, delivery.count(email))
            if (index == 0) {
                assertNotEquals(originalCode, delivery.latestCode(email))
                verify(email, originalCode, 400)
            }
            ageLatestChallenge(email)
        }
        resend(email)
        assertEquals(5, delivery.count(email))
        resend(uniqueEmail())
        verify(email, delivery.latestCode(email), 200)
    }

    @Test
    fun `provider failure preserves unverified registration and permits a later resend`() {
        val email = uniqueEmail()
        delivery.unavailable = true
        register(email)
        assertEquals(0, delivery.count(email))
        assertEquals(false, accounts.findByEmail(email)?.emailVerified)
        login(email, 401, "identity.email_not_verified")
        ageLatestChallenge(email)
        resend(email)
        assertEquals(0, delivery.count(email))
        ageLatestChallenge(email)
        delivery.unavailable = false
        resend(email)
        verify(email, delivery.latestCode(email), 200)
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

    private fun verify(email: String, code: String, expectedStatus: Int) {
        submitCode(email, code).andExpect {
            status { isEqualTo(expectedStatus) }
            if (expectedStatus == 200) {
                jsonPath("$.emailVerified") { value(true) }
                jsonPath("$.phoneVerified") { value(false) }
            } else {
                jsonPath("$.code") { value("identity.email_verification_invalid") }
            }
        }
    }

    private fun submitCode(email: String, code: String) = mockMvc.post("/api/v1/auth/email/verify") {
        contentType = MediaType.APPLICATION_JSON
        content = """{"email":"$email","code":"$code"}"""
    }

    private fun ageLatestChallenge(email: String) {
        jdbc.update(
            "update email_verification_challenges set created_at = now() - interval '61 seconds' where email = ? and invalidated_at is null",
            email,
        )
    }

    private fun resend(email: String) {
        mockMvc.post("/api/v1/auth/email/verification/resend") {
            contentType = MediaType.APPLICATION_JSON
            content = """{"email":"$email"}"""
        }.andExpect {
            status { isAccepted() }
            content { string("") }
        }
        await().atMost(Duration.ofSeconds(5)).until {
            resendExecutor.activeCount == 0 && resendExecutor.threadPoolExecutor.queue.isEmpty()
        }
    }

    private fun uniqueEmail() = "verify-${UUID.randomUUID()}@example.test"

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
    private val codes = ConcurrentHashMap<String, CopyOnWriteArrayList<String>>()
    @Volatile var unavailable = false

    override fun sendVerificationEmail(email: String, code: String) {
        if (unavailable) throw EmailVerificationDeliveryUnavailableException()
        codes.computeIfAbsent(email) { CopyOnWriteArrayList() }.add(code)
    }

    fun latestCode(email: String): String = requireNotNull(codes[email]?.lastOrNull())
    fun count(email: String): Int = codes[email]?.size ?: 0
    fun reset() {
        codes.clear()
        unavailable = false
    }
}
