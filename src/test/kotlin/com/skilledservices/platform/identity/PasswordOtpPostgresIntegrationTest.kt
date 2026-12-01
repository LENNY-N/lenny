package com.skilledservices.platform.identity

import com.skilledservices.platform.identity.domain.*
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.test.context.TestConfiguration
import org.springframework.boot.testcontainers.service.connection.ServiceConnection
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Import
import org.springframework.context.annotation.Primary
import org.springframework.http.MediaType
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.get
import org.springframework.test.web.servlet.post
import org.testcontainers.junit.jupiter.Container
import org.testcontainers.junit.jupiter.Testcontainers
import org.testcontainers.postgresql.PostgreSQLContainer
import tools.jackson.databind.ObjectMapper
import java.time.Instant
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

@SpringBootTest
@AutoConfigureMockMvc
@Testcontainers
@Import(PasswordOtpPostgresIntegrationTest.DeliveryConfiguration::class)
class PasswordOtpPostgresIntegrationTest {
    @Autowired private lateinit var mvc: MockMvc
    @Autowired private lateinit var accounts: AccountStore
    @Autowired private lateinit var hash: PasswordHashPort
    @Autowired private lateinit var json: ObjectMapper
    @Autowired private lateinit var jdbc: JdbcTemplate
    @Autowired private lateinit var delivery: CapturingPasswordDelivery

    @Test
    fun `registration accepts a strong eight character password and rejects predictable passwords for both roles`() {
        for (role in listOf("customers", "service-providers")) {
            val path = "/api/v1/auth/register/$role"
            val email = "${UUID.randomUUID()}@example.test"
            for (weak in listOf("short7!", "12345678", "Password123", "ሀ".repeat(25))) {
                request(path, """{"email":"$email","password":"$weak"}""").andExpect {
                    status { isBadRequest() }
                    jsonPath("$.code") { value("identity.password_policy") }
                }
            }
            request(path, """{"email":"$email","password":"$NEW_PASSWORD"}""").andExpect {
                status { isCreated() }
            }
        }
    }

    @Test
    fun `forgot by email resets the password and rejects replay and old sessions`() {
        val account = account()
        val contact = """"email":"${account.email}""""
        val oldSession = login(account, ORIGINAL_PASSWORD)
        request("/api/v1/auth/password/forgot", "{$contact}").andExpect {
            status { isAccepted() }
            content { string("") }
        }
        val code = delivery.code(account.email!!)
        assertTrue(code.matches(Regex("[0-9]{6}")))
        assertEquals(32, jdbc.queryForObject(
            "select octet_length(code_hash) from password_otp_challenges where account_id = ?",
            Int::class.java, account.id,
        ))
        request("/api/v1/auth/password/reset", """{$contact,"code":"$code","newPassword":"12345678"}""").andExpect {
            status { isBadRequest() }
            jsonPath("$.code") { value("identity.password_policy") }
        }
        reset(contact, code).andExpect { status { isNoContent() } }
        reset(contact, code).andExpect {
            status { isBadRequest() }
            jsonPath("$.code") { value("identity.password_otp_invalid") }
        }
        request("/api/v1/auth/login", """{$contact,"password":"$ORIGINAL_PASSWORD"}""").andExpect { status { isUnauthorized() } }
        request("/api/v1/auth/refresh", """{"refreshToken":"${oldSession.refresh}"}""").andExpect { status { isUnauthorized() } }
        mvc.get("/api/v1/me") { header("Authorization", "Bearer ${oldSession.access}") }.andExpect { status { isUnauthorized() } }
        assertTrue(login(account, NEW_PASSWORD).access.isNotEmpty())
    }

    @Test
    fun `settings uses the verified phone and a separate code from recovery`() {
        val account = account(phoneVerified = true)
        val other = account()
        val contact = """"phone":"${account.phone}""""
        val session = login(account, ORIGINAL_PASSWORD)
        val otherSession = login(other, ORIGINAL_PASSWORD)
        request("/api/v1/me/password/otp", """{"channel":"PHONE"}""").andExpect { status { isUnauthorized() } }
        request("/api/v1/auth/password/forgot", "{$contact}").andExpect { status { isAccepted() } }
        val recoveryCode = delivery.code(account.phone!!)
        val changeBody = """{"channel":"PHONE","code":"$recoveryCode","newPassword":"$NEW_PASSWORD"}"""
        request("/api/v1/me/password/change", changeBody, session.access).andExpect { status { isBadRequest() } }
        request("/api/v1/me/password/otp", """{"channel":"PHONE"}""", session.access).andExpect { status { isAccepted() } }
        val settingsCode = delivery.code(account.phone)
        val validChangeBody = """{"channel":"PHONE","code":"$settingsCode","newPassword":"$NEW_PASSWORD"}"""
        request("/api/v1/me/password/change", validChangeBody, otherSession.access).andExpect { status { isBadRequest() } }
        request("/api/v1/me/password/change", validChangeBody, session.access).andExpect { status { isNoContent() } }
        reset(contact, recoveryCode).andExpect { status { isBadRequest() } }
        login(account, NEW_PASSWORD)
    }

    @Test
    fun `codes respect cooldown replacement expiry and the attempt limit`() {
        val account = account(phoneVerified = true)
        val phone = account.phone!!
        val contact = """"phone":"$phone""""
        val body = "{$contact}"
        request("/api/v1/auth/password/forgot", body).andExpect { status { isAccepted() } }
        val first = delivery.code(phone)
        request("/api/v1/auth/password/forgot", body).andExpect { status { isAccepted() } }
        assertNull(delivery.poll(phone, 350))
        jdbc.update("update password_otp_challenges set created_at=now()-interval '61 seconds', expires_at=now()-interval '1 second' where account_id=?", account.id)
        reset(contact, first).andExpect { status { isBadRequest() } }
        request("/api/v1/auth/password/forgot", body).andExpect { status { isAccepted() } }
        val latest = delivery.code(phone)
        reset(contact, first).andExpect { status { isBadRequest() } }
        repeat(4) { reset(contact, first).andExpect { status { isBadRequest() } } }
        reset(contact, latest).andExpect { status { isBadRequest() } }
        assertEquals(5, jdbc.queryForObject(
            "select max(attempts) from password_otp_challenges where account_id=?", Int::class.java, account.id,
        ))
        login(account, ORIGINAL_PASSWORD)
    }

    @Test
    fun `unknown and unverified contacts receive the same response without delivery`() {
        val account = account()
        listOf(account.phone!!, "+251911234568").forEach { phone ->
            request("/api/v1/auth/password/forgot", """{"phone":"$phone"}""").andExpect {
                status { isAccepted() }
                content { string("") }
            }
            assertNull(delivery.poll(phone, 300))
            reset(""""phone":"$phone"""", "123456").andExpect {
                status { isBadRequest() }
                jsonPath("$.code") { value("identity.password_otp_invalid") }
            }
        }
    }

    @Test
    fun `hourly limit applies across verified delivery channels for the same account`() {
        val account = account(phoneVerified = true)
        val emailBody = """{"email":"${account.email}"}"""
        repeat(5) {
            request("/api/v1/auth/password/forgot", emailBody).andExpect { status { isAccepted() } }
            delivery.code(account.email!!)
            jdbc.update("update password_otp_challenges set created_at=created_at-interval '61 seconds' where account_id=?", account.id)
        }
        val phone = account.phone!!
        request("/api/v1/auth/password/forgot", """{"phone":"$phone"}""").andExpect { status { isAccepted() } }
        assertNull(delivery.poll(phone, 350))
        assertEquals(5, jdbc.queryForObject(
            "select count(*) from password_otp_challenges where account_id=?", Int::class.java, account.id,
        ))
    }

    private fun reset(contact: String, code: String) = request(
        "/api/v1/auth/password/reset", """{$contact,"code":"$code","newPassword":"$NEW_PASSWORD"}""",
    )

    private fun request(path: String, body: String, token: String? = null) = mvc.post(path) {
        contentType = MediaType.APPLICATION_JSON
        content = body
        token?.let { header("Authorization", "Bearer $it") }
    }

    private fun login(account: Account, password: String): Session {
        val response = request("/api/v1/auth/login", """{"email":"${account.email}","password":"$password"}""")
            .andExpect { status { isOk() } }.andReturn().response.contentAsString
        val body = json.readTree(response)
        return Session(body.path("accessToken").stringValue(), body.path("refreshToken").stringValue())
    }

    private fun account(phoneVerified: Boolean = false): Account {
        val id = UUID.randomUUID()
        val phone = "+2519" + Math.floorMod(id.hashCode(), 100_000_000).toString().padStart(8, '0')
        val now = Instant.now()
        return accounts.save(Account(id, "$id@example.test", phone, hash.hash(ORIGINAL_PASSWORD), AccountStatus.ACTIVE,
            setOf(AccountRole.CUSTOMER), true, phoneVerified, 1, now, now))
    }

    private data class Session(val access: String, val refresh: String)

    @TestConfiguration
    class DeliveryConfiguration {
        @Bean fun capturingPasswordDelivery() = CapturingPasswordDelivery()
        @Bean @Primary fun fakePasswordEmail(delivery: CapturingPasswordDelivery) =
            PasswordOtpEmailDelivery(delivery::record)
        @Bean @Primary fun fakePasswordSms(delivery: CapturingPasswordDelivery) = object : PhoneOtpDeliveryPort {
            override fun send(phone: String, code: String) = error("Unexpected contact-verification SMS")
            override fun sendPasswordCode(phone: String, code: String) = delivery.record(phone, code)
        }
    }

    class CapturingPasswordDelivery {
        private val codes = ConcurrentHashMap<String, LinkedBlockingQueue<String>>()
        fun record(address: String, code: String) { queue(address).add(code) }
        fun code(address: String): String = assertNotNull(poll(address, 5000), "Expected delivery")
        fun poll(address: String, milliseconds: Long): String? = queue(address).poll(milliseconds, TimeUnit.MILLISECONDS)
        private fun queue(address: String) = codes.computeIfAbsent(address) { LinkedBlockingQueue() }
    }

    companion object {
        private const val ORIGINAL_PASSWORD = "original-test-password"
        private const val NEW_PASSWORD = "v4*M3!xA"
        @Container @ServiceConnection @JvmStatic val postgres = PostgreSQLContainer("postgres:17-alpine")
    }
}
