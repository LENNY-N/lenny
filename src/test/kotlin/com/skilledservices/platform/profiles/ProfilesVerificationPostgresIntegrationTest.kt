package com.skilledservices.platform.profiles

import com.jayway.jsonpath.JsonPath
import com.skilledservices.platform.identity.application.AuthResult
import com.skilledservices.platform.identity.application.AuthService
import com.skilledservices.platform.identity.application.ClientContext
import com.skilledservices.platform.identity.application.RegistrationCommand
import com.skilledservices.platform.identity.domain.Account
import com.skilledservices.platform.identity.domain.AccountRole
import com.skilledservices.platform.identity.domain.AccountStatus
import com.skilledservices.platform.identity.domain.AccountStore
import com.skilledservices.platform.identity.domain.AccessTokenPort
import com.skilledservices.platform.identity.domain.PasswordHashPort
import com.skilledservices.platform.profiles.application.CustomerEligibilityService
import com.skilledservices.platform.profiles.application.ProfileService
import com.skilledservices.platform.profiles.application.ProviderEligibilityService
import com.skilledservices.platform.profiles.domain.CustomerProfileStore
import com.skilledservices.platform.profiles.domain.MarketplaceVerificationStatus
import com.skilledservices.platform.profiles.domain.VerificationDecisionStore
import com.skilledservices.platform.profiles.domain.VerificationEvidence
import com.skilledservices.platform.profiles.domain.VerificationEvidenceStore
import com.skilledservices.platform.shared.storage.ProtectedObjectStorage
import com.skilledservices.platform.shared.storage.ProtectedStorageUnavailableException
import org.hamcrest.Matchers.hasItems
import org.hamcrest.Matchers.hasSize
import org.hamcrest.Matchers.contains
import org.hamcrest.Matchers.nullValue
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.testcontainers.service.connection.ServiceConnection
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc
import org.springframework.http.MediaType
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.dao.DataIntegrityViolationException
import org.springframework.test.context.TestPropertySource
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.get
import org.springframework.test.web.servlet.multipart
import org.springframework.test.web.servlet.put
import org.springframework.test.web.servlet.post
import org.springframework.mock.web.MockMultipartFile
import org.testcontainers.junit.jupiter.Container
import org.testcontainers.junit.jupiter.Testcontainers
import org.testcontainers.postgresql.PostgreSQLContainer
import org.mockito.ArgumentMatchers.anyString
import org.mockito.ArgumentMatchers.any
import org.mockito.ArgumentMatchers.anyList
import org.mockito.Mockito.doAnswer
import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import java.time.Clock
import java.nio.file.Files
import java.nio.file.Path
import java.util.UUID
import java.util.concurrent.CyclicBarrier
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import javax.imageio.ImageIO
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

@SpringBootTest
@AutoConfigureMockMvc
@Testcontainers
@TestPropertySource(properties = [
    "platform.protected-storage.local-root=build/test-protected",
])
class ProfilesVerificationPostgresIntegrationTest {
    @Autowired lateinit var mockMvc: MockMvc
    @Autowired lateinit var authService: AuthService
    @Autowired lateinit var accountStore: AccountStore
    @Autowired lateinit var passwordHashPort: PasswordHashPort
    @Autowired lateinit var accessTokenPort: AccessTokenPort
    @Autowired lateinit var profileService: ProfileService
    @Autowired lateinit var customerProfileStore: CustomerProfileStore
    @Autowired lateinit var customerEligibility: CustomerEligibilityService
    @Autowired lateinit var providerEligibility: ProviderEligibilityService
    @Autowired lateinit var decisionStore: VerificationDecisionStore
    @Autowired lateinit var clock: Clock
    @Autowired lateinit var jdbc: JdbcTemplate
    @MockitoSpyBean lateinit var storage: ProtectedObjectStorage
    @MockitoSpyBean lateinit var evidenceStore: VerificationEvidenceStore

    private val context = ClientContext("integration-test", "127.0.0.1")

    @Test
    fun `public district catalog returns only the eleven Addis Ababa districts`() {
        mockMvc.get("/api/v1/districts")
            .andExpect {
                status { isOk() }
                jsonPath("$", hasSize<Any>(11))
                jsonPath("$[*].nameAm", hasSize<Any>(11))
                jsonPath("$[3].nameAm") { value("ቦሌ") }
                jsonPath("$[*].id") {
                    value(
                        contains(
                            "addis-ketema",
                            "akaki-kaliti",
                            "arada",
                            "bole",
                            "gullele",
                            "kirkos",
                            "kolfe-keraniyo",
                            "lemi-kura",
                            "lideta",
                            "nifas-silik-lafto",
                            "yeka",
                        ),
                    )
                }
                jsonPath("$[*].name") {
                    value(
                        contains(
                            "Addis Ketema",
                            "Akaki Kaliti",
                            "Arada",
                            "Bole",
                            "Gullele",
                            "Kirkos",
                            "Kolfe Keraniyo",
                            "Lemi Kura",
                            "Lideta",
                            "Nifas Silik Lafto",
                            "Yeka",
                        ),
                    )
                }
                jsonPath("$[*].city") {
                    value(contains(*Array(11) { "Addis Ababa" }))
                }
            }
    }

    @Test
    fun `customer can complete the profile in Amharic and submit identity evidence`() {
        val customer = registerCustomer()
        markEmailVerified(customer)
        mockMvc.get("/api/v1/districts") { param("q", "ቦሌ") }.andExpect {
            status { isOk() }
            jsonPath("$.length()") { value(1) }
            jsonPath("$[0].id") { value("bole") }
            jsonPath("$[0].cityAm") { value("አዲስ አበባ") }
        }
        mockMvc.put("/api/v1/customers/me/profile") {
            bearer(customer.accessToken)
            contentType = MediaType.APPLICATION_JSON
            content = """{"fullName":"ሳራ ታደሰ","email":"${customer.account.email}","phone":null,"preferredLanguage":"am","serviceAreaName":"ቦሌ"}"""
        }.andExpect {
            status { isOk() }
            jsonPath("$.fullName") { value("ሳራ ታደሰ") }
            jsonPath("$.serviceAreaId") { value("bole") }
            jsonPath("$.serviceAreaName") { value("Bole") }
            jsonPath("$.serviceAreaNameAm") { value("ቦሌ") }
        }
        mockMvc.get("/api/v1/customers/me/profile") { bearer(customer.accessToken) }.andExpect {
            status { isOk() }; jsonPath("$.fullName") { value("ሳራ ታደሰ") }
        }
        mockMvc.put("/api/v1/customers/me/profile") {
            bearer(customer.accessToken)
            contentType = MediaType.APPLICATION_JSON
            content = """{"fullName":"ሳራ ታደሰ","email":"${customer.account.email}","phone":null,"preferredLanguage":"am","serviceAreaId":"yeka","serviceAreaName":"ቦሌ"}"""
        }.andExpect { status { isBadRequest() } }
        submitEvidence("/api/v1/customers/me/verification/submissions", customer.accessToken)
        decide(createAdminAccessToken(), customer.verifications.single().id, "APPROVED", "የመታወቂያ ማስረጃው ተመርምሯል።")
    }

    @Test
    fun `customer and provider onboarding verification and eligibility flow`() {
        val customer = registerCustomer()
        val otherCustomer = registerCustomer()
        val provider = registerProvider()
        val otherProvider = registerProvider()
        val admin = createAdminAccessToken()

        markEmailVerified(customer)
        markEmailVerified(otherCustomer)
        markEmailVerified(provider)

        mockMvc.get("/api/v1/customers/me/onboarding") { bearer(customer.accessToken) }
            .andExpect {
                status { isOk() }
                jsonPath("$.role") { value("CUSTOMER") }
                jsonPath("$.accountStatus") { value("ACTIVE") }
                jsonPath("$.setupStatus") { value("IN_PROGRESS") }
                jsonPath("$.setupComplete") { value(false) }
                jsonPath("$.marketplaceEligible") { value(false) }
                jsonPath("$.contactVerification.emailVerified") { value(true) }
                jsonPath("$.contactVerification.phoneVerified") { value(false) }
                jsonPath("$.requirements.fullNameProvided") { value(false) }
                jsonPath("$.requirements.serviceAreaSelected") { value(false) }
                jsonPath("$.requirements.preferredLanguageSelected") { value(false) }
                jsonPath("$.requirements.requiredContactVerified") { value(true) }
                jsonPath("$.verificationStatus") { value("PENDING") }
                jsonPath("$.verificationSubmittedAt") { value(nullValue()) }
            }

        mockMvc.put("/api/v1/customers/me/profile") {
            bearer(customer.accessToken)
            contentType = MediaType.APPLICATION_JSON
            content = customerProfileJson(customer, "Sara Tadesse", "+2519${randomDigits()}", "en", "bole")
        }.andExpect {
            status { isOk() }
            jsonPath("$.setupComplete") { value(true) }
            jsonPath("$.fullName") { value("Sara Tadesse") }
            jsonPath("$.email") { value(customer.account.email) }
            jsonPath("$.emailVerified") { value(true) }
            jsonPath("$.phoneVerified") { value(false) }
            jsonPath("$.serviceAreaId") { value("bole") }
            jsonPath("$.serviceAreaName") { value("Bole") }
            jsonPath("$.preferredLanguage") { value("en") }
            jsonPath("$.profilePhotoUrl") { value(nullValue()) }
        }

        mockMvc.get("/api/v1/customers/me/profile") { bearer(otherCustomer.accessToken) }
            .andExpect { status { isNotFound() } }
        mockMvc.put("/api/v1/customers/me/profile") {
            bearer(otherCustomer.accessToken)
            contentType = MediaType.APPLICATION_JSON
            content = customerProfileJson(otherCustomer, "Other Customer", null, "en", "yeka")
        }.andExpect { status { isOk() } }
        assertEquals("Bole", profileService.getCustomer(customer.account.id).profile.serviceAreaName)

        mockMvc.put("/api/v1/customers/me/profile") {
            bearer(otherCustomer.accessToken)
            contentType = MediaType.APPLICATION_JSON
            content = customerProfileJson(otherCustomer, "Other Customer", null, "en", "bole-medhanialem")
        }.andExpect {
            status { isOk() }
            jsonPath("$.serviceAreaId") { value("bole") }
            jsonPath("$.serviceAreaName") { value("Bole") }
        }

        mockMvc.put("/api/v1/customers/me/profile") {
            bearer(otherCustomer.accessToken)
            contentType = MediaType.APPLICATION_JSON
            content = customerProfileJson(otherCustomer, "Other Customer", null, "en", "not-an-addis-district")
        }.andExpect {
            status { isBadRequest() }
            jsonPath("$.code") { value("PROFILE_INVALID") }
        }

        mockMvc.get("/api/v1/customers/me/profile") { bearer(customer.accessToken) }
            .andExpect {
                status { isOk() }
                jsonPath("$.accountId") { value(customer.account.id.toString()) }
                jsonPath("$.fullName") { value("Sara Tadesse") }
                jsonPath("$.serviceAreaId") { value("bole") }
                jsonPath("$.createdAt") { exists() }
                jsonPath("$.updatedAt") { exists() }
            }

        mockMvc.put("/api/v1/customers/me/profile") {
            bearer(customer.accessToken)
            contentType = MediaType.APPLICATION_JSON
            content = """{"fullName":"Sara Tadesse","email":"different@example.com","phone":null,"preferredLanguage":"en","serviceAreaId":"bole"}"""
        }.andExpect {
            status { isBadRequest() }
            jsonPath("$.code") { value("identity.contact_email_mismatch") }
        }

        val existingProfile = profileService.getCustomer(customer.account.id).profile
        customerProfileStore.save(
            existingProfile.copy(serviceAreaId = "legacy-area", serviceAreaName = "Legacy Area"),
        )
        mockMvc.get("/api/v1/customers/me/profile") { bearer(customer.accessToken) }
            .andExpect {
                status { isOk() }
                jsonPath("$.serviceAreaId") { value("legacy-area") }
                jsonPath("$.serviceAreaName") { value("Legacy Area") }
            }
        mockMvc.put("/api/v1/customers/me/profile") {
            bearer(customer.accessToken)
            contentType = MediaType.APPLICATION_JSON
            content = customerProfileJson(customer, "Sara Tadesse Updated", null, "en", "legacy-area")
        }.andExpect {
            status { isOk() }
            jsonPath("$.serviceAreaId") { value("legacy-area") }
            jsonPath("$.serviceAreaName") { value("Legacy Area") }
        }

        mockMvc.put("/api/v1/providers/me/profile") {
            bearer(provider.accessToken)
            contentType = MediaType.APPLICATION_JSON
            content = providerProfileJson("Plumbing and water-system specialist")
        }.andExpect {
            status { isOk() }
            jsonPath("$.setupComplete") { value(true) }
            jsonPath("$.fullName") { value("Provider Test") }
            jsonPath("$.email") { value(provider.account.email) }
            jsonPath("$.emailVerified") { value(true) }
            jsonPath("$.phoneVerified") { value(false) }
        }
        mockMvc.get("/api/v1/providers/me/profile") { bearer(otherProvider.accessToken) }
            .andExpect { status { isNotFound() } }
        assertEquals("Addis Ababa", profileService.getProvider(provider.account.id).serviceArea)

        mockMvc.put("/api/v1/providers/me/profile") {
            bearer(provider.accessToken)
            contentType = MediaType.APPLICATION_JSON
            content = providerProfileJson("Updated while marketplace verification remains pending")
        }.andExpect { status { isOk() } }
        assertFalse(providerEligibility.isMarketplaceEligible(provider.account.id))

        mockMvc.put("/api/v1/providers/me/profile") {
            bearer(otherProvider.accessToken)
            contentType = MediaType.APPLICATION_JSON
            content = providerProfileJson("Valid description for semantic validation", skill = " a ")
        }.andExpect {
            status { isBadRequest() }
            jsonPath("$.code") { value("PROFILE_INVALID") }
        }

        mockMvc.put("/api/v1/providers/me/availability") {
            bearer(provider.accessToken)
            contentType = MediaType.APPLICATION_JSON
            content = """{"available":true,"ranges":[{"dayOfWeek":"MONDAY","startTime":"08:00:00","endTime":"12:00:00"},{"dayOfWeek":"SATURDAY","startTime":"09:00:00","endTime":"15:00:00"}]}"""
        }.andExpect {
            status { isOk() }
            jsonPath("$.available") { value(true) }
            jsonPath("$.ranges", hasSize<Any>(2))
        }
        mockMvc.put("/api/v1/providers/me/availability") {
            bearer(provider.accessToken)
            contentType = MediaType.APPLICATION_JSON
            content = """{"available":true,"ranges":[{"dayOfWeek":"MONDAY","startTime":"12:00:00","endTime":"12:00:00"}]}"""
        }.andExpect {
            status { isBadRequest() }
            jsonPath("$.code") { value("INVALID_AVAILABILITY_RANGE") }
        }
        mockMvc.put("/api/v1/providers/me/availability") {
            bearer(provider.accessToken)
            contentType = MediaType.APPLICATION_JSON
            content = """{"available":true,"ranges":[{"dayOfWeek":"WEDNESDAY","startTime":"07:30:00","endTime":"14:00:00"}]}"""
        }.andExpect {
            status { isOk() }
            jsonPath("$.ranges", hasSize<Any>(1))
        }
        mockMvc.put("/api/v1/providers/me/availability") {
            bearer(provider.accessToken)
            contentType = MediaType.APPLICATION_JSON
            content = """{"available":true,"ranges":[{"dayOfWeek":"MONDAY","startTime":"08:00:00","endTime":"12:00:00"},{"dayOfWeek":"MONDAY","startTime":"08:00:00","endTime":"12:00:00"}]}"""
        }.andExpect {
            status { isBadRequest() }
            jsonPath("$.code") { value("INVALID_AVAILABILITY_RANGE") }
        }
        mockMvc.get("/api/v1/providers/me/availability") { bearer(otherProvider.accessToken) }
            .andExpect {
                status { isOk() }
                jsonPath("$.available") { value(false) }
                jsonPath("$.ranges", hasSize<Any>(0))
            }
        mockMvc.put("/api/v1/providers/me/availability") {
            bearer(otherProvider.accessToken)
            contentType = MediaType.APPLICATION_JSON
            content = """{"available":true,"ranges":[{"dayOfWeek":"TUESDAY","startTime":"10:00:00","endTime":"11:00:00"}]}"""
        }.andExpect { status { isOk() } }
        mockMvc.get("/api/v1/providers/me/availability") { bearer(provider.accessToken) }
            .andExpect { jsonPath("$.ranges", hasSize<Any>(1)) }

        assertFalse(customerEligibility.canCreateMarketplaceRequest(customer.account.id))
        val customerEvidence = submitEvidence("/api/v1/customers/me/verification/submissions", customer.accessToken)
        val providerEvidence = submitEvidence("/api/v1/providers/me/verification/submissions", provider.accessToken, true)
        assertFalse(providerEligibility.isMarketplaceEligible(provider.account.id))

        mockMvc.post("/api/v1/admin/verifications/${customer.verifications.single().id}/decision") {
            bearer(customer.accessToken)
            contentType = MediaType.APPLICATION_JSON
            content = """{"decision":"APPROVED","reason":"Self approval must not be possible."}"""
        }.andExpect { status { isForbidden() } }

        mockMvc.get("/api/v1/admin/verifications?status=PENDING") { bearer(customer.accessToken) }
            .andExpect { status { isForbidden() } }
        mockMvc.get("/api/v1/admin/verifications?status=PENDING") { bearer(admin) }
            .andExpect {
                status { isOk() }
                jsonPath("$.items[*].id") {
                    value(hasItems(customer.verifications.single().id.toString(), provider.verifications.single().id.toString()))
                }
            }

        mockMvc.get("/api/v1/verifications/evidence/$customerEvidence/content") { bearer(otherCustomer.accessToken) }
            .andExpect {
                status { isForbidden() }
                jsonPath("$.code") { value("FORBIDDEN_VERIFICATION_ACCESS") }
            }
        mockMvc.get("/api/v1/verifications/evidence/$customerEvidence/content") { bearer(admin) }
            .andExpect {
                status { isOk() }
                content { bytes(png) }
                header { string("Cache-Control", "no-store") }
            }
        mockMvc.get("/api/v1/verifications/evidence/$customerEvidence/content")
            .andExpect { status { isUnauthorized() } }
        mockMvc.get("/api/v1/verifications/evidence/$customerEvidence/content") { bearer(customer.accessToken) }
            .andExpect { status { isOk() }; content { bytes(png) } }

        val customerVerificationId = customer.verifications.single().id
        val customerGet = "/api/v1/customers/me/verification"
        val firstSubmission = UUID.fromString(JsonPath.read<String>(
            mockMvc.get(customerGet) { bearer(customer.accessToken) }.andReturn().response.contentAsString,
            "$.submissions[0].id",
        ))
        decide(admin, customerVerificationId, "REJECTED", "Required information is incomplete.")
        mockMvc.get(customerGet) { bearer(customer.accessToken) }.andExpect {
            jsonPath("$.rejectionReason") { value("Required information is incomplete.") }
            jsonPath("$.decisionReason") { value("Required information is incomplete.") }
        }
        assertFalse(customerEligibility.canCreateMarketplaceRequest(customer.account.id))
        submitEvidence("/api/v1/customers/me/verification/submissions", customer.accessToken)
        mockMvc.get(customerGet) { bearer(customer.accessToken) }.andExpect {
            jsonPath("$.rejectionReason") { value(nullValue()) }
            jsonPath("$.submissions[1].id") { value(firstSubmission.toString()) }
            jsonPath("$.submissions[1].evidence[?(@.identifier == 'identity-front')].id") {
                value(hasItems(customerEvidence.toString()))
            }
        }
        mockMvc.post("/api/v1/admin/verifications/$customerVerificationId/decision") {
            bearer(admin)
            contentType = MediaType.APPLICATION_JSON
            content = """{"decision":"APPROVED","reason":"Stale review attempt","submissionId":"$firstSubmission"}"""
        }.andExpect { status { isConflict() } }
        decide(admin, customerVerificationId, "APPROVED", "Submitted verification information reviewed.")
        assertTrue(customerEligibility.canCreateMarketplaceRequest(customer.account.id))

        val providerVerificationId = provider.verifications.single().id
        decide(admin, providerVerificationId, "REJECTED", "Qualification evidence needs clarification.")
        assertFalse(providerEligibility.isMarketplaceEligible(provider.account.id))
        mockMvc.put("/api/v1/providers/me/profile") {
            bearer(provider.accessToken)
            contentType = MediaType.APPLICATION_JSON
            content = providerProfileJson("Provider profile remains editable after rejection")
        }.andExpect { status { isOk() } }
        submitEvidence("/api/v1/providers/me/verification/submissions", provider.accessToken)
        decide(admin, providerVerificationId, "APPROVED", "Professional evidence reviewed.")
        assertTrue(providerEligibility.isMarketplaceEligible(provider.account.id))

        val providerDecisions = decisionStore.findByVerificationId(providerVerificationId)
        assertEquals(2, providerDecisions.size)
        assertNotNull(providerDecisions.first().reviewerAdminId)
        assertNotNull(providerDecisions.first().decidedAt)

        mockMvc.get("/api/v1/customers/me/onboarding") { bearer(customer.accessToken) }
            .andExpect {
                status { isOk() }
                jsonPath("$.verificationStatus") { value(MarketplaceVerificationStatus.APPROVED.name) }
                jsonPath("$.marketplaceEligible") { value(true) }
                jsonPath("$.setupComplete") { value(true) }
                jsonPath("$.setupStatus") { value("COMPLETE") }
                jsonPath("$.contactVerification.emailVerified") { value(true) }
                jsonPath("$.contactVerification.phoneVerified") { value(false) }
            }
        mockMvc.get("/api/v1/providers/me/onboarding") { bearer(provider.accessToken) }
            .andExpect {
                status { isOk() }
                jsonPath("$.verificationStatus") { value(MarketplaceVerificationStatus.APPROVED.name) }
                jsonPath("$.marketplaceEligible") { value(true) }
                jsonPath("$.setupComplete") { value(true) }
            }

        assertNotEquals(customerEvidence, providerEvidence)

        val openApi = mockMvc.get("/v3/api-docs").andExpect {
            status { isOk() }
            jsonPath("$.paths['/api/v1/providers/me/availability']") { exists() }
            jsonPath("$.paths['/api/v1/admin/verifications/{verificationId}/decision']") { exists() }
        }.andReturn().response.contentAsString
        val snapshotDirectory = Path.of("build", "generated-openapi")
        Files.createDirectories(snapshotDirectory)
        Files.writeString(snapshotDirectory.resolve("openapi.json"), openApi)
    }

    private fun registerCustomer(): AuthResult = authService.registerCustomer(
        RegistrationCommand("customer-${UUID.randomUUID()}@example.com", null, "correct-horse-battery-staple"), context,
    )

    @Test
    fun `multipart validation rejects incomplete or invalid evidence without changing state`() {
        val customer = registerCustomer()
        val provider = registerProvider()
        val path = "/api/v1/customers/me/verification/submissions"
        val documents = identity(true)
        multipartEvidence(path, null, documents).andExpect { status { isUnauthorized() } }
        multipartEvidence(path, provider.accessToken, documents).andExpect { status { isForbidden() } }
        multipartEvidence("/api/v1/providers/me/verification/submissions", customer.accessToken, documents)
            .andExpect { status { isForbidden() } }
        multipartEvidence(path, customer.accessToken, documents, documents.dropLast(1)).andExpect {
            status { isBadRequest() }
            jsonPath("$.code") { value("INVALID_VERIFICATION_EVIDENCE") }
            jsonPath("$.requestId") { exists() }
        }
        val selfies = listOf(
            Triple(Upload("selfie", "SELFIE", byteArrayOf()), 400, "INVALID_VERIFICATION_EVIDENCE"),
            Triple(Upload("selfie", "SELFIE", pdf), 400, "INVALID_VERIFICATION_EVIDENCE"),
            Triple(Upload("selfie", "SELFIE", pdf, "application/pdf"), 415, "UNSUPPORTED_UPLOAD_TYPE"),
            Triple(Upload("selfie", "SELFIE", png, "image/webp"), 415, "UNSUPPORTED_UPLOAD_TYPE"),
            Triple(Upload("selfie", "SELFIE", ByteArray(5 * 1024 * 1024 + 1)), 413, "UPLOAD_TOO_LARGE"),
        )
        for ((upload, expectedStatus, code) in selfies) {
            multipartEvidence(path, customer.accessToken, documents.dropLast(1) + upload).andExpect {
                status { isEqualTo(expectedStatus) }
                jsonPath("$.code") { value(code) }
            }
        }
        multipartEvidence(path, customer.accessToken, documents + Upload("cv", "CV", pdf, "application/pdf")).andExpect {
            status { isBadRequest() }
            jsonPath("$.code") { value("INVALID_VERIFICATION_EVIDENCE") }
        }
        mockMvc.get("/api/v1/customers/me/verification") { bearer(customer.accessToken) }.andExpect {
            status { isOk() }
            jsonPath("$.submittedAt") { doesNotExist() }
            jsonPath("$.submissions", hasSize<Any>(0))
        }
        multipartEvidence(path, customer.accessToken, documents,
            extraMetadata = ""","status":"APPROVED","accountId":"${provider.account.id}","subjectUserId":"${provider.account.id}""""
        ).andExpect {
            status { isOk() }
            jsonPath("$.subjectUserId") { value(customer.account.id.toString()) }
            jsonPath("$.status") { value("PENDING") }
        }
        multipartEvidence(path, customer.accessToken, documents).andExpect { status { isConflict() } }
        mockMvc.post("/api/v1/admin/verifications/${customer.verifications.single().id}/decision") {
            bearer(createAdminAccessToken())
            contentType = MediaType.APPLICATION_JSON
            content = """{"decision":"REJECTED","reason":"   "}"""
        }.andExpect { status { isBadRequest() } }
    }

    @Test
    fun `failed second storage write rolls back metadata and deletes attempted objects`() {
        val customer = registerCustomer()
        val written = mutableListOf<String>()
        doAnswer { call ->
            val key = call.getArgument<String>(0)
            written += key
            call.callRealMethod()
            if (written.size == 2) throw ProtectedStorageUnavailableException()
            null
        }.`when`(storage).put(anyString(), any(ByteArray::class.java) ?: byteArrayOf(), anyString())
        multipartEvidence("/api/v1/customers/me/verification/submissions", customer.accessToken, identity()).andExpect {
            status { isServiceUnavailable() }
        }
        assertFailedSubmission(customer, written)
    }

    @Test
    fun `failed evidence persistence rolls back metadata and deletes protected files`() {
        val customer = registerCustomer()
        val written = mutableListOf<String>()
        doAnswer { call ->
            written += call.getArgument<String>(0)
            call.callRealMethod()
            null
        }.`when`(storage).put(anyString(), any(ByteArray::class.java) ?: byteArrayOf(), anyString())
        doAnswer { call ->
            call.callRealMethod()
            throw DataIntegrityViolationException("Simulated evidence persistence failure")
        }.`when`(evidenceStore).saveAll(anyList<VerificationEvidence>())
        multipartEvidence("/api/v1/customers/me/verification/submissions", customer.accessToken, identity()).andExpect {
            status { isConflict() }
        }
        assertFailedSubmission(customer, written)
    }

    private fun assertFailedSubmission(customer: AuthResult, written: List<String>) {
        assertEquals(2, written.size)
        assertTrue(written.none { Files.exists(Path.of("build/test-protected", it)) })
        assertEquals(0, jdbc.queryForObject(
            "select count(*) from verification_submissions where verification_id = ?",
            Int::class.java, customer.verifications.single().id,
        ))
        assertEquals(0, jdbc.queryForObject(
            "select count(*) from protected_objects where created_by = ?",
            Int::class.java, customer.account.id,
        ))
        mockMvc.get("/api/v1/customers/me/verification") { bearer(customer.accessToken) }.andExpect {
            status { isOk() }
            jsonPath("$.submittedAt") { doesNotExist() }
            jsonPath("$.submissions", hasSize<Any>(0))
        }
    }

    @Test
    fun `concurrent submissions and decisions serialize on the verification record`() {
        val customer = registerCustomer()
        val admin = createAdminAccessToken()
        val root = "/api/v1/customers/me/verification"
        val verificationId = customer.verifications.single().id
        val submissions = concurrently {
            multipartEvidence("$root/submissions", customer.accessToken, identity()).andReturn().response.status
        }
        assertEquals(listOf(200, 409), submissions)
        val review = mockMvc.get(root) { bearer(customer.accessToken) }.andExpect {
            jsonPath("$.submissions", hasSize<Any>(1))
        }.andReturn().response.contentAsString
        val submissionId = JsonPath.read<String>(review, "$.submissions[0].id")
        val decisions = concurrently {
            mockMvc.post("/api/v1/admin/verifications/$verificationId/decision") {
                bearer(admin)
                contentType = MediaType.APPLICATION_JSON
                content = """{"decision":"REJECTED","reason":"Please rescan the document.","submissionId":"$submissionId"}"""
            }.andReturn().response.status
        }
        assertEquals(listOf(200, 409), decisions)
        assertEquals(1, decisionStore.findByVerificationId(verificationId).size)
    }

    private fun concurrently(operation: () -> Int): List<Int> {
        val barrier = CyclicBarrier(2)
        return Executors.newFixedThreadPool(2).use { executor ->
            val requests = List(2) {
                executor.submit<Int> {
                    barrier.await(15, TimeUnit.SECONDS)
                    operation()
                }
            }
            requests.map { it.get(30, TimeUnit.SECONDS) }.sorted()
        }
    }

    private fun registerProvider(): AuthResult = authService.registerServiceProvider(
        RegistrationCommand("provider-${UUID.randomUUID()}@example.com", null, "correct-horse-battery-staple"), context,
    )

    private fun markEmailVerified(result: AuthResult) {
        val account = accountStore.findById(result.account.id)!!
        accountStore.save(account.copy(emailVerified = true, updatedAt = clock.instant()))
    }

    private fun createAdminAccessToken(): String {
        val now = clock.instant()
        val admin = accountStore.save(
            Account(
                UUID.randomUUID(), "admin-${UUID.randomUUID()}@example.com", null,
                passwordHashPort.hash("admin-password-value"), AccountStatus.ACTIVE, setOf(AccountRole.ADMIN),
                emailVerified = true, phoneVerified = false, credentialVersion = 1, createdAt = now, updatedAt = now,
            ),
        )
        return accessTokenPort.issue(admin, UUID.randomUUID(), now).value
    }

    private class Upload(
        val identifier: String,
        val type: String,
        val bytes: ByteArray,
        val mediaType: String = "image/png",
    ) {
        val filename = "$identifier." + if (mediaType == "application/pdf") "pdf" else "png"
    }

    private val png = ByteArrayOutputStream().also {
        ImageIO.write(BufferedImage(1, 1, BufferedImage.TYPE_INT_RGB), "png", it)
    }.toByteArray()
    private val pdf = "%PDF-1.4\n%%EOF".toByteArray()

    private fun identity(twoSided: Boolean = false): List<Upload> {
        val type = if (twoSided) "Renewed Driver's License" else "Valid Passport"
        return buildList {
            add(Upload("identity-front", type, png))
            if (twoSided) add(Upload("identity-back", type, png))
            add(Upload("selfie", "SELFIE", png))
        }
    }

    private fun multipartEvidence(
        path: String,
        token: String?,
        evidence: List<Upload>,
        files: List<Upload> = evidence,
        extraMetadata: String = "",
    ) = mockMvc.multipart(path) {
        val descriptors = evidence.joinToString(",") { """{"identifier":"${it.identifier}","type":"${it.type}"}""" }
        file(MockMultipartFile(
            "metadata", "metadata.json", MediaType.APPLICATION_JSON_VALUE,
            """{"evidence":[$descriptors]$extraMetadata}""".toByteArray(),
        ))
        files.forEach { file(MockMultipartFile("files", it.filename, it.mediaType, it.bytes)) }
        token?.let { bearer(it) }
    }

    private fun submitEvidence(path: String, accessToken: String, withSupport: Boolean = false): UUID {
        val evidence = identity(withSupport) + if (withSupport) listOf(
            Upload("cv", "CV", pdf, "application/pdf"),
            Upload("qualification-1", "QUALIFICATION", pdf, "application/pdf"),
            Upload("work-photo-1", "WORK_PHOTO", pdf, "application/pdf"),
        ) else emptyList()
        val response = multipartEvidence(path, accessToken, evidence).andExpect {
            status { isOk() }
            jsonPath("$.status") { value("PENDING") }
            jsonPath("$.submittedAt") { exists() }
            jsonPath("$.rejectionReason") { value(nullValue()) }
            jsonPath("$.submissions[0].evidence", hasSize<Any>(evidence.size))
            for (item in evidence) {
                val pathToItem = "$.submissions[0].evidence[?(@.identifier == '${item.identifier}')]"
                jsonPath("$pathToItem.type") { value(hasItems(item.type)) }
                jsonPath("$pathToItem.originalFilename") { value(hasItems(item.filename)) }
            }
        }.andReturn().response.contentAsString
        return UUID.fromString(JsonPath.read<List<String>>(
            response, "$.submissions[0].evidence[?(@.identifier == 'identity-front')].id",
        ).single())
    }

    private fun decide(adminToken: String, verificationId: UUID, decision: String, reason: String) {
        mockMvc.post("/api/v1/admin/verifications/$verificationId/decision") {
            bearer(adminToken)
            contentType = MediaType.APPLICATION_JSON
            content = """{"decision":"$decision","reason":"$reason"}"""
        }.andExpect {
            status { isOk() }
            jsonPath("$.status") { value(decision) }
            jsonPath("$.reviewerAdminId") { exists() }
            jsonPath("$.reviewedAt") { exists() }
        }
    }

    private fun providerProfileJson(description: String, skill: String = "Plumbing") =
        """{"fullName":"Provider Test","professionalDescription":"$description","skills":["$skill"],"experienceYears":5,"serviceArea":"Addis Ababa","pricingSummary":"Pricing depends on scope","portfolioSummary":"Residential plumbing work"}"""

    private fun customerProfileJson(
        customer: AuthResult,
        fullName: String,
        phone: String?,
        preferredLanguage: String,
        serviceAreaId: String,
    ) = """{"fullName":"$fullName","email":"${customer.account.email}","phone":${phone?.let { "\"$it\"" } ?: "null"},"preferredLanguage":"$preferredLanguage","serviceAreaId":"$serviceAreaId"}"""

    private fun randomDigits() = UUID.randomUUID().toString().filter(Char::isDigit).padEnd(8, '7').take(8)

    private fun org.springframework.test.web.servlet.MockHttpServletRequestDsl.bearer(token: String) {
        header("Authorization", "Bearer $token")
    }

    companion object {
        @Container
        @ServiceConnection
        @JvmStatic
        val postgres = PostgreSQLContainer("postgres:17-alpine")
    }
}
