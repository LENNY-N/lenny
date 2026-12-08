package com.skilledservices.platform.identity

import com.jayway.jsonpath.JsonPath
import com.skilledservices.platform.identity.application.AuthService
import com.skilledservices.platform.identity.application.ClientContext
import com.skilledservices.platform.identity.application.RegistrationCommand
import com.skilledservices.platform.identity.domain.PhoneOtpDeliveryPort
import com.skilledservices.platform.identity.domain.PhoneOtpGatewayUnavailableException
import com.skilledservices.platform.identity.infrastructure.persistence.PhoneOtpChallengeJpaRepository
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
import org.springframework.http.MediaType
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.get
import org.springframework.test.web.servlet.post
import org.springframework.test.web.servlet.put
import org.hamcrest.Matchers.containsInAnyOrder
import org.hamcrest.Matchers.hasSize
import org.testcontainers.junit.jupiter.Container
import org.testcontainers.junit.jupiter.Testcontainers
import org.testcontainers.postgresql.PostgreSQLContainer
import java.time.Instant
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import org.hamcrest.Matchers.nullValue

@SpringBootTest
@AutoConfigureMockMvc
@Testcontainers
@Import(PhoneOtpPostgresIntegrationTest.PhoneOtpTestConfiguration::class)
class PhoneOtpPostgresIntegrationTest {
    @Autowired lateinit var mockMvc: MockMvc
    @Autowired lateinit var authService: AuthService
    @Autowired lateinit var delivery: FakePhoneOtpDelivery
    @Autowired lateinit var challenges: PhoneOtpChallengeJpaRepository

    private val client = ClientContext("phone-otp-test", "127.0.0.1")

    @BeforeEach
    fun reset() {
        delivery.reset()
    }

    @Test
    fun `seeded Addis service catalog includes the expanded bilingual categories`() {
        mockMvc.get("/api/v1/categories")
            .andExpect {
                status { isOk() }
                jsonPath("$", hasSize<Any>(15))
                jsonPath("$[*].name.en") {
                    value(
                        containsInAnyOrder(
                            "Plumbing", "Electrical", "House Cleaning", "Carpentry", "Painting",
                            "Appliance Repair", "Air Conditioning/Refrigeration", "General Maintenance", "Tutoring",
                            "Moving and Packing", "Metalwork and Welding", "Tile Installation and Repair",
                            "Home Technology", "Gardening and Yard Care", "Pest Control",
                        ),
                    )
                }
                jsonPath("$[*].subcategories", org.hamcrest.Matchers.everyItem(hasSize<Any>(3)))
                jsonPath("$[?(@.name.en == 'Tutoring')].name.am") { value(org.hamcrest.Matchers.contains("የግል ትምህርት")) }
                jsonPath("$[?(@.name.en == 'Plumbing')].name.am") { value(org.hamcrest.Matchers.contains("የቧንቧ ሥራ")) }
            }
    }

    @Test
    fun `provider identity fields persist privately and contact changes require reverification`() {
        val originalPhone = randomPhone()
        val provider = registerProvider(originalPhone)
        val changedEmail = "changed-${UUID.randomUUID()}@example.com"
        val changedPhone = randomPhone()

        mockMvc.put("/api/v1/providers/me/profile") {
            bearer(provider.accessToken)
            contentType = MediaType.APPLICATION_JSON
            content = providerProfileJson("Abebe Kebede", changedEmail, changedPhone)
        }.andExpect {
            status { isOk() }
            jsonPath("$.fullName") { value("Abebe Kebede") }
            jsonPath("$.email") { value(changedEmail) }
            jsonPath("$.emailVerified") { value(false) }
            jsonPath("$.phone") { value(changedPhone) }
            jsonPath("$.phoneVerified") { value(false) }
            jsonPath("$.setupComplete") { value(false) }
        }

        mockMvc.get("/api/v1/providers/me/profile") { bearer(provider.accessToken) }
            .andExpect {
                status { isOk() }
                jsonPath("$.fullName") { value("Abebe Kebede") }
                jsonPath("$.email") { value(changedEmail) }
                jsonPath("$.phone") { value(changedPhone) }
            }

        val ownerOfDuplicate = registerProvider(randomPhone())
        mockMvc.put("/api/v1/providers/me/profile") {
            bearer(provider.accessToken)
            contentType = MediaType.APPLICATION_JSON
            content = providerProfileJson("Abebe Kebede", requireNotNull(ownerOfDuplicate.account.email), changedPhone)
        }.andExpect {
            status { isConflict() }
            jsonPath("$.code") { value("identity.contact_already_registered") }
        }

        val legacyClient = registerProvider(randomPhone())
        mockMvc.put("/api/v1/providers/me/profile") {
            bearer(legacyClient.accessToken)
            contentType = MediaType.APPLICATION_JSON
            content = """{"professionalDescription":"Experienced legacy client professional","skills":["Electrical"],"experienceYears":3,"serviceArea":"Addis Ababa","pricingSummary":"Pricing depends on scope","dateOfBirth":"1990-05-10","gender":"MALE"}"""
        }.andExpect {
            status { isOk() }
            jsonPath("$.fullName") { value(org.hamcrest.Matchers.nullValue()) }
            jsonPath("$.email") { value(legacyClient.account.email) }
            jsonPath("$.setupComplete") { value(false) }
        }

        mockMvc.get("/v3/api-docs").andExpect {
            status { isOk() }
            jsonPath("$.components.schemas.PublicProviderResponse.properties.email") { doesNotExist() }
            jsonPath("$.components.schemas.PublicProviderResponse.properties.phone") { doesNotExist() }
            jsonPath("$.components.schemas.PublicProviderResponse.properties.dateOfBirth") { doesNotExist() }
            jsonPath("$.components.schemas.PublicProviderResponse.properties.gender") { exists() }
            jsonPath("$.components.schemas.ProviderCustomerProfileResponse.properties.dateOfBirth") { doesNotExist() }
            jsonPath("$.components.schemas.ProviderCustomerProfileResponse.properties.gender") { exists() }
            jsonPath("$.components.schemas.ProviderProfileResponse.properties.email") { exists() }
            jsonPath("$.components.schemas.ProviderProfileResponse.properties.phone") { exists() }
            jsonPath("$.components.schemas.ProviderProfileResponse.properties.dateOfBirth") { exists() }
            jsonPath("$.components.schemas.ProviderProfileResponse.properties.gender") { exists() }
            jsonPath("$.components.schemas.CustomerProfileResponse.properties.dateOfBirth") { exists() }
            jsonPath("$.components.schemas.CustomerProfileResponse.properties.gender") { exists() }
        }
    }

    @Test
    fun `otp verifies only the owning current phone and cannot be replayed`() {
        val phone = randomPhone()
        val provider = registerProvider(phone)

        mockMvc.post("/api/v1/me/contact-verification/phone/otp") {
            contentType = MediaType.APPLICATION_JSON
            content = """{"phone":"$phone"}"""
        }.andExpect { status { isUnauthorized() } }

        val response = mockMvc.post("/api/v1/me/contact-verification/phone/otp") {
            bearer(provider.accessToken)
            contentType = MediaType.APPLICATION_JSON
            content = """{"phone":"$phone"}"""
        }.andExpect {
            status { isAccepted() }
            jsonPath("$.challengeId") { exists() }
            jsonPath("$.expiresAt") { exists() }
            jsonPath("$.resendAvailableAt") { exists() }
            jsonPath("$.code") { doesNotExist() }
        }.andReturn().response.contentAsString
        val challengeId = UUID.fromString(JsonPath.read(response, "$.challengeId"))
        val code = delivery.codeFor(phone)
        val stored = challenges.findById(challengeId).orElseThrow()
        assertNotEquals(code, stored.otpHash)
        assertEquals(phone, stored.phone)

        val other = registerProvider(randomPhone())
        mockMvc.post("/api/v1/me/contact-verification/phone/otp/verify") {
            bearer(other.accessToken)
            contentType = MediaType.APPLICATION_JSON
            content = """{"challengeId":"$challengeId","code":"$code"}"""
        }.andExpect {
            status { isForbidden() }
            jsonPath("$.code") { value("identity.phone_otp_forbidden") }
        }

        mockMvc.post("/api/v1/me/contact-verification/phone/otp/verify") {
            bearer(provider.accessToken)
            contentType = MediaType.APPLICATION_JSON
            content = """{"challengeId":"$challengeId","code":"000000"}"""
        }.andExpect {
            status { isBadRequest() }
            jsonPath("$.code") { value("identity.phone_otp_invalid") }
        }

        mockMvc.post("/api/v1/me/contact-verification/phone/otp/verify") {
            bearer(provider.accessToken)
            contentType = MediaType.APPLICATION_JSON
            content = """{"challengeId":"$challengeId","code":"$code"}"""
        }.andExpect {
            status { isOk() }
            jsonPath("$.emailVerified") { value(false) }
            jsonPath("$.phoneVerified") { value(true) }
        }

        mockMvc.post("/api/v1/me/contact-verification/phone/otp/verify") {
            bearer(provider.accessToken)
            contentType = MediaType.APPLICATION_JSON
            content = """{"challengeId":"$challengeId","code":"$code"}"""
        }.andExpect {
            status { isConflict() }
            jsonPath("$.code") { value("identity.phone_otp_used") }
        }
    }

    @Test
    fun `otp expiration cooldown rate limit attempt limit and gateway failure are enforced`() {
        val phone = randomPhone()
        val provider = registerProvider(phone)
        val challengeId = requestOtp(provider.accessToken, phone)
        val firstCode = delivery.codeFor(phone)

        mockMvc.post("/api/v1/me/contact-verification/phone/otp") {
            bearer(provider.accessToken)
            contentType = MediaType.APPLICATION_JSON
            content = """{"phone":"$phone"}"""
        }.andExpect {
            status { isTooManyRequests() }
            jsonPath("$.code") { value("identity.phone_otp_cooldown") }
        }

        val expired = challenges.findById(challengeId).orElseThrow()
        expired.createdAt = Instant.now().minusSeconds(600)
        expired.expiresAt = Instant.now().minusSeconds(300)
        challenges.save(expired)
        mockMvc.post("/api/v1/me/contact-verification/phone/otp/verify") {
            bearer(provider.accessToken)
            contentType = MediaType.APPLICATION_JSON
            content = """{"challengeId":"$challengeId","code":"$firstCode"}"""
        }.andExpect {
            status { isGone() }
            jsonPath("$.code") { value("identity.phone_otp_expired") }
        }

        repeat(4) { index ->
            val requested = requestOtp(provider.accessToken, phone)
            val challenge = challenges.findById(requested).orElseThrow()
            challenge.createdAt = Instant.now().minusSeconds(61L * (index + 1))
            challenges.save(challenge)
        }
        mockMvc.post("/api/v1/me/contact-verification/phone/otp") {
            bearer(provider.accessToken)
            contentType = MediaType.APPLICATION_JSON
            content = """{"phone":"$phone"}"""
        }.andExpect {
            status { isTooManyRequests() }
            jsonPath("$.code") { value("identity.phone_otp_rate_limit") }
        }

        val attemptPhone = randomPhone()
        val attemptProvider = registerProvider(attemptPhone)
        val attemptChallenge = requestOtp(attemptProvider.accessToken, attemptPhone)
        repeat(4) {
            verifyWrong(attemptProvider.accessToken, attemptChallenge, expectedStatus = 400)
        }
        verifyWrong(attemptProvider.accessToken, attemptChallenge, expectedStatus = 429)

        val failedPhone = randomPhone()
        val failedProvider = registerProvider(failedPhone)
        val before = challenges.count()
        delivery.fail = true
        mockMvc.post("/api/v1/me/contact-verification/phone/otp") {
            bearer(failedProvider.accessToken)
            contentType = MediaType.APPLICATION_JSON
            content = """{"phone":"$failedPhone"}"""
        }.andExpect {
            status { isBadGateway() }
            jsonPath("$.code") { value("identity.phone_otp_gateway_unavailable") }
        }
        assertEquals(before, challenges.count(), "failed SMS submission must roll back its challenge")
    }

    @Test
    fun `either verified contact completes provider contact requirement while approval remains separate`() {
        val phone = randomPhone()
        val provider = registerProvider(phone)
        mockMvc.put("/api/v1/providers/me/profile") {
            bearer(provider.accessToken)
            contentType = MediaType.APPLICATION_JSON
            content = providerProfileJson("Sara Tadesse", requireNotNull(provider.account.email), phone)
        }.andExpect { jsonPath("$.setupComplete") { value(false) } }

        val challengeId = requestOtp(provider.accessToken, phone)
        val code = delivery.codeFor(phone)
        mockMvc.post("/api/v1/me/contact-verification/phone/otp/verify") {
            bearer(provider.accessToken)
            contentType = MediaType.APPLICATION_JSON
            content = """{"challengeId":"$challengeId","code":"$code"}"""
        }.andExpect { status { isOk() } }

        mockMvc.get("/api/v1/providers/me/onboarding") { bearer(provider.accessToken) }
            .andExpect {
                status { isOk() }
                jsonPath("$.setupComplete") { value(true) }
                jsonPath("$.contactVerification.emailVerified") { value(false) }
                jsonPath("$.contactVerification.phoneVerified") { value(true) }
                jsonPath("$.requirements.requiredContactVerified") { value(true) }
                jsonPath("$.marketplaceEligible") { value(false) }
                jsonPath("$.verificationStatus") { value("PENDING") }
            }
    }

    @Test
    fun `public phone OTP creates and logs in phone-only customers and providers with single-use tokens`() {
        val customerPhone = randomPhone()
        val customerToken = verifyPublicOtp(customerPhone)
        val customerRegistration = mockMvc.post("/api/v1/auth/register/phone/customers") {
            contentType = MediaType.APPLICATION_JSON
            content = """{"verificationToken":"$customerToken"}"""
        }.andExpect {
            status { isCreated() }
            jsonPath("$.user.email") { doesNotExist() }
            jsonPath("$.user.phone") { value(customerPhone) }
            jsonPath("$.user.contactVerification.emailVerified") { value(false) }
            jsonPath("$.user.contactVerification.phoneVerified") { value(true) }
        }.andReturn().response.contentAsString
        val accessToken = JsonPath.read<String>(customerRegistration, "$.accessToken")

        mockMvc.post("/api/v1/auth/register/phone/customers") {
            contentType = MediaType.APPLICATION_JSON
            content = """{"verificationToken":"$customerToken"}"""
        }.andExpect {
            status { isConflict() }
            jsonPath("$.code") { value("identity.phone_auth_token_used") }
        }
        val firstAuthChallenge = challenges.findById(UUID.fromString(customerToken.substringBefore('.'))).orElseThrow()
        firstAuthChallenge.createdAt = Instant.now().minusSeconds(61)
        challenges.save(firstAuthChallenge)

        mockMvc.put("/api/v1/customers/me/profile") {
            bearer(accessToken)
            contentType = MediaType.APPLICATION_JSON
            content = """{"fullName":"Phone Customer","email":null,"phone":"$customerPhone","preferredLanguage":"en","serviceAreaId":"bole","dateOfBirth":"1994-07-20","gender":"FEMALE"}"""
        }.andExpect {
            status { isOk() }
            jsonPath("$.email") { doesNotExist() }
            jsonPath("$.phoneVerified") { value(true) }
            jsonPath("$.setupComplete") { value(true) }
        }

        val loginToken = verifyPublicOtp(customerPhone)
        mockMvc.post("/api/v1/auth/login/phone") {
            contentType = MediaType.APPLICATION_JSON
            content = """{"verificationToken":"$loginToken"}"""
        }.andExpect {
            status { isOk() }
            jsonPath("$.user.phone") { value(customerPhone) }
            jsonPath("$.refreshToken") { exists() }
        }

        val providerPhone = randomPhone()
        val providerToken = verifyPublicOtp(providerPhone)
        mockMvc.post("/api/v1/auth/register/phone/service-providers") {
            contentType = MediaType.APPLICATION_JSON
            content = """{"verificationToken":"$providerToken"}"""
        }.andExpect {
            status { isCreated() }
            jsonPath("$.user.roles[0]") { value("SERVICE_PROVIDER") }
            jsonPath("$.user.contactVerification.phoneVerified") { value(true) }
        }
    }

    @Test
    fun `public phone OTP and exchange-token expiration are rejected`() {
        val expiredOtpPhone = randomPhone()
        val challengeId = requestPublicOtp(expiredOtpPhone)
        val code = delivery.codeFor(expiredOtpPhone)
        val challenge = challenges.findById(challengeId).orElseThrow()
        challenge.createdAt = Instant.now().minusSeconds(301)
        challenge.expiresAt = Instant.now().minusSeconds(1)
        challenges.save(challenge)
        mockMvc.post("/api/v1/auth/phone/otp/verify") {
            contentType = MediaType.APPLICATION_JSON
            content = """{"challengeId":"$challengeId","code":"$code"}"""
        }.andExpect {
            status { isGone() }
            jsonPath("$.code") { value("identity.phone_otp_expired") }
        }

        val expiredTokenPhone = randomPhone()
        val token = verifyPublicOtp(expiredTokenPhone)
        val tokenChallengeId = UUID.fromString(token.substringBefore('.'))
        val tokenChallenge = challenges.findById(tokenChallengeId).orElseThrow()
        tokenChallenge.exchangeExpiresAt = Instant.now().minusSeconds(1)
        challenges.save(tokenChallenge)
        mockMvc.post("/api/v1/auth/register/phone/customers") {
            contentType = MediaType.APPLICATION_JSON
            content = """{"verificationToken":"$token"}"""
        }.andExpect {
            status { isGone() }
            jsonPath("$.code") { value("identity.phone_auth_token_expired") }
        }
    }

    private fun requestOtp(token: String, phone: String): UUID {
        val response = mockMvc.post("/api/v1/me/contact-verification/phone/otp") {
            bearer(token)
            contentType = MediaType.APPLICATION_JSON
            content = """{"phone":"$phone"}"""
        }.andExpect { status { isAccepted() } }.andReturn().response.contentAsString
        return UUID.fromString(JsonPath.read(response, "$.challengeId"))
    }

    private fun requestPublicOtp(phone: String): UUID {
        val response = mockMvc.post("/api/v1/auth/phone/otp") {
            contentType = MediaType.APPLICATION_JSON
            content = """{"phone":"$phone"}"""
        }.andExpect {
            status { isAccepted() }
            jsonPath("$.code") { doesNotExist() }
        }.andReturn().response.contentAsString
        return UUID.fromString(JsonPath.read(response, "$.challengeId"))
    }

    private fun verifyPublicOtp(phone: String): String {
        val challengeId = requestPublicOtp(phone)
        val code = delivery.codeFor(phone)
        val response = mockMvc.post("/api/v1/auth/phone/otp/verify") {
            contentType = MediaType.APPLICATION_JSON
            content = """{"challengeId":"$challengeId","code":"$code"}"""
        }.andExpect {
            status { isOk() }
            jsonPath("$.verificationToken") { exists() }
        }.andReturn().response.contentAsString
        return JsonPath.read(response, "$.verificationToken")
    }

    private fun verifyWrong(token: String, challengeId: UUID, expectedStatus: Int) {
        val phone = challenges.findById(challengeId).orElseThrow().phone
        val wrongCode = if (delivery.codeFor(phone) == "999999") "888888" else "999999"
        mockMvc.post("/api/v1/me/contact-verification/phone/otp/verify") {
            bearer(token)
            contentType = MediaType.APPLICATION_JSON
            content = """{"challengeId":"$challengeId","code":"$wrongCode"}"""
        }.andExpect { status { isEqualTo(expectedStatus) } }
    }

    private fun registerProvider(phone: String) = authService.registerServiceProvider(
        RegistrationCommand("provider-${UUID.randomUUID()}@example.com", phone, "correct-horse-battery-staple"), client,
    )

    private fun providerProfileJson(fullName: String, email: String, phone: String) =
        """{"fullName":"$fullName","email":"$email","phone":"$phone","professionalDescription":"Experienced home services professional","skills":["Plumbing"],"experienceYears":5,"serviceArea":"Addis Ababa","pricingSummary":"Pricing depends on scope","portfolioSummary":"Residential work","dateOfBirth":"1990-05-10","gender":"MALE"}"""

    private fun randomPhone() = "+2519" + UUID.randomUUID().toString().filter(Char::isDigit).padEnd(8, '7').take(8)

    private fun org.springframework.test.web.servlet.MockHttpServletRequestDsl.bearer(token: String) {
        header("Authorization", "Bearer $token")
    }

    @TestConfiguration
    class PhoneOtpTestConfiguration {
        @Bean @Primary fun phoneOtpDelivery() = FakePhoneOtpDelivery()
    }

    companion object {
        @Container @ServiceConnection @JvmStatic
        val postgres = PostgreSQLContainer("postgres:17-alpine")
    }
}

class FakePhoneOtpDelivery : PhoneOtpDeliveryPort {
    private val codes = ConcurrentHashMap<String, String>()
    @Volatile var fail: Boolean = false

    override fun send(phone: String, code: String) {
        if (fail) throw PhoneOtpGatewayUnavailableException()
        codes[phone] = code
    }

    fun codeFor(phone: String): String = requireNotNull(codes[phone])
    fun reset() {
        fail = false
        codes.clear()
    }
}
