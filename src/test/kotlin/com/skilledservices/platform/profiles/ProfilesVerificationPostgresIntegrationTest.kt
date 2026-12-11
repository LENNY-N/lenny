package com.skilledservices.platform.profiles

import com.jayway.jsonpath.JsonPath
import com.skilledservices.platform.identity.application.AuthResult
import com.skilledservices.platform.identity.application.AuthService
import com.skilledservices.platform.identity.application.ClientContext
import com.skilledservices.platform.identity.application.RegistrationCommand
import com.skilledservices.platform.identity.domain.Account
import com.skilledservices.platform.identity.domain.AccountGender
import com.skilledservices.platform.identity.domain.AccountRole
import com.skilledservices.platform.identity.domain.AccountStatus
import com.skilledservices.platform.identity.domain.AccountStore
import com.skilledservices.platform.identity.domain.AccessTokenPort
import com.skilledservices.platform.identity.domain.PasswordHashPort
import com.skilledservices.platform.profiles.application.CustomerEligibilityService
import com.skilledservices.platform.profiles.application.EvidenceUpload
import com.skilledservices.platform.profiles.application.ProfileService
import com.skilledservices.platform.profiles.application.ProviderEligibilityService
import com.skilledservices.platform.profiles.application.VerificationUploadRecovery
import com.skilledservices.platform.profiles.application.VerificationTrustService
import com.skilledservices.platform.profiles.domain.CustomerProfileStore
import com.skilledservices.platform.profiles.domain.InvalidVerificationEvidenceException
import com.skilledservices.platform.profiles.domain.MarketplaceSubjectType
import com.skilledservices.platform.profiles.domain.MarketplaceVerificationStatus
import com.skilledservices.platform.profiles.domain.VerificationDecisionStore
import com.skilledservices.platform.profiles.domain.VerificationEvidence
import com.skilledservices.platform.profiles.domain.VerificationEvidenceStore
import com.skilledservices.platform.profiles.domain.UploadTooLargeException
import com.skilledservices.platform.shared.storage.ProtectedObjectStorage
import com.skilledservices.platform.shared.storage.ProtectedObjectWriteOutcomeUnknownException
import com.skilledservices.platform.shared.storage.ProtectedObject
import com.skilledservices.platform.shared.storage.ProtectedObjectStore
import com.skilledservices.platform.shared.storage.ProtectedStorageProperties
import com.skilledservices.platform.shared.storage.ProtectedStorageUnavailableException
import org.apache.pdfbox.pdmodel.PDDocument
import org.apache.pdfbox.pdmodel.PDPage
import org.flywaydb.core.Flyway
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
import org.springframework.mock.web.MockPart
import org.testcontainers.junit.jupiter.Container
import org.testcontainers.junit.jupiter.Testcontainers
import org.testcontainers.postgresql.PostgreSQLContainer
import org.mockito.ArgumentMatchers.anyString
import org.mockito.ArgumentMatchers.any
import org.mockito.ArgumentMatchers.anyList
import org.mockito.Mockito.doAnswer
import org.mockito.Mockito.doReturn
import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import java.time.Clock
import java.time.LocalDate
import java.nio.file.Files
import java.nio.file.Path
import java.util.UUID
import java.util.concurrent.CyclicBarrier
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import javax.imageio.ImageIO
import javax.sql.DataSource
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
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
    @Autowired lateinit var dataSource: DataSource
    @Autowired lateinit var uploadRecovery: VerificationUploadRecovery
    @Autowired lateinit var verificationTrust: VerificationTrustService
    @Autowired lateinit var protectedObjectStore: ProtectedObjectStore
    @MockitoSpyBean lateinit var storage: ProtectedObjectStorage
    @MockitoSpyBean lateinit var storageProperties: ProtectedStorageProperties
    @MockitoSpyBean lateinit var evidenceStore: VerificationEvidenceStore

    private val context = ClientContext("integration-test", "127.0.0.1")

    @Test
    fun `provider document update retains identity approval and history and replaces only supplied types`() {
        val provider = registerProvider()
        val path = "/api/v1/providers/me/verification"
        val files = listOf(Upload("cv-new", "CV", pdf, "application/pdf"), Upload("certificate-new", "CERTIFICATE", pdf, "application/pdf"))
        multipartEvidence("$path/documents", provider.accessToken, files, method = "PUT")
            .andExpect { status { isConflict() } }
        submitEvidence("$path/submissions", provider.accessToken, true)
        multipartEvidence("$path/documents", provider.accessToken, files, method = "PUT")
            .andExpect { status { isConflict() } }
        val original = verificationTrust.getForCurrent(provider.account.id, MarketplaceSubjectType.PROVIDER)
        decide(createAdminAccessToken(), original.verification.id, "APPROVED", "Identity reviewed")
        multipartEvidence("$path/documents", null, files, method = "PUT")
            .andExpect { status { isUnauthorized() } }
        multipartEvidence("$path/documents", registerCustomer().accessToken, files, method = "PUT")
            .andExpect { status { isForbidden() } }
        multipartEvidence("$path/documents", provider.accessToken, identity(), method = "PUT")
            .andExpect { status { isBadRequest() } }
        multipartEvidence("$path/documents", provider.accessToken,
            listOf(Upload("broken", "CV", byteArrayOf(1, 2, 3), "application/pdf")), method = "PUT")
            .andExpect { status { isBadRequest() } }
        assertEquals(original.verification.currentSubmissionId,
            verificationTrust.getForCurrent(provider.account.id, MarketplaceSubjectType.PROVIDER).verification.currentSubmissionId)
        multipartEvidence("$path/documents", provider.accessToken, files, method = "PUT")
            .andExpect {
                status { isOk() }
                jsonPath("$.status") { value("APPROVED") }
                jsonPath("$.submissions", hasSize<Any>(2))
                jsonPath("$.submissions[0].evidence", hasSize<Any>(7))
                jsonPath("$.submissions[0].evidence[?(@.type == 'CV')].identifier", contains("cv-new"))
            }
        val updated = verificationTrust.getForCurrent(provider.account.id, MarketplaceSubjectType.PROVIDER)
        assertNotEquals(original.verification.currentSubmissionId, updated.verification.currentSubmissionId)
        val retainedId = original.submissions.first().evidence.single { it.identifier == "identity-front" }.protectedObjectId
        assertEquals(retainedId, updated.submissions.first().evidence.single { it.identifier == "identity-front" }.protectedObjectId)
        assertEquals(6, updated.submissions.last().evidence.size)
    }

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

        val currentCustomerAttempt = currentAttempt("customers", customer.accessToken)
        mockMvc.post("/api/v1/admin/verifications/${customer.verifications.single().id}/decision") {
            bearer(customer.accessToken)
            contentType = MediaType.APPLICATION_JSON
            content = """{"decision":"APPROVED","reason":"Self approval must not be possible.","submissionId":"$currentCustomerAttempt"}"""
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
        mockMvc.post("/api/v1/admin/verifications/$customerVerificationId/decision") {
            bearer(admin)
            contentType = MediaType.APPLICATION_JSON
            content = """{"decision":"APPROVED","reason":"The attempt was omitted."}"""
        }.andExpect { status { isBadRequest() } }
        val providerAttempt = currentAttempt("providers", provider.accessToken)
        mockMvc.post("/api/v1/admin/verifications/$customerVerificationId/decision") {
            bearer(admin)
            contentType = MediaType.APPLICATION_JSON
            content = """{"decision":"APPROVED","reason":"Different applicant.","submissionId":"$providerAttempt"}"""
        }.andExpect { status { isConflict() } }
        mockMvc.get(customerGet) { bearer(customer.accessToken) }.andExpect {
            jsonPath("$.status") { value("PENDING") }
            jsonPath("$.decisions", hasSize<Any>(1))
        }
        assertFalse(customerEligibility.canCreateMarketplaceRequest(customer.account.id))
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
            jsonPath("$.paths['/api/v1/verifications/evidence/{evidenceId}/content'].get.responses['200'].content['image/png'].schema.format") { value("binary") }
            jsonPath("$.paths['/api/v1/verifications/evidence/{evidenceId}/content'].get.responses['403'].content['application/problem+json'].schema['\$ref']") {
                value("#/components/schemas/ProblemDetail")
            }
            jsonPath("$.components.schemas.EvidenceDescriptorRequest.properties.identifier.minLength") { value(1) }
            jsonPath("$.components.schemas.EvidenceDescriptorRequest.properties.identifier.maxLength") { value(100) }
            jsonPath("$.components.schemas.EvidenceDescriptorRequest.properties.identifier.pattern") { value("^[A-Za-z0-9_-]{1,100}$") }
            jsonPath("$.components.schemas.VerificationDecisionRequest.required", hasItems("submissionId", "decision", "reason"))
            for (role in listOf("customers", "providers")) {
                val upload = "$.paths['/api/v1/$role/me/verification/submissions'].post.requestBody.content['multipart/form-data']"
                jsonPath("$upload.encoding.metadata.contentType") { value("application/json") }
                jsonPath("$upload.schema.properties.files.items.format") { value("binary") }
            }
        }.andReturn().response.contentAsString
        val snapshotDirectory = Path.of("build", "generated-openapi")
        Files.createDirectories(snapshotDirectory)
        Files.writeString(snapshotDirectory.resolve("openapi.json"), openApi)
    }

    @Test
    fun `gender migration clears legacy choices and preserves selected male and female values`() {
        val migration = requireNotNull(javaClass.getResource("/db/migration/V38__restrict_account_gender.sql")).readText()
        dataSource.connection.use { connection ->
            connection.autoCommit = false
            try {
                connection.createStatement().use { statement ->
                    statement.execute("create temporary table accounts (id int primary key, gender varchar(32), updated_at timestamptz, constraint ck_accounts_gender check (gender in ('MALE','FEMALE','OTHER','NON_BINARY','PREFER_NOT_TO_SAY'))) on commit drop")
                    statement.execute("create temporary table customer_profiles (account_id int, setup_complete boolean) on commit drop")
                    statement.execute("create temporary table provider_profiles (account_id int, setup_complete boolean) on commit drop")
                    statement.execute("insert into accounts (id, gender) values (1,'MALE'),(2,'FEMALE'),(3,'OTHER'),(4,'NON_BINARY'),(5,'PREFER_NOT_TO_SAY')")
                    statement.execute("insert into customer_profiles select id,true from accounts")
                    statement.execute("insert into provider_profiles select id,true from accounts")
                    for (sql in migration.split(';').filter { it.isNotBlank() }) statement.execute(sql)
                    statement.executeQuery("select count(*) from accounts where gender is null").use {
                        it.next()
                        assertEquals(3, it.getInt(1))
                    }
                    statement.executeQuery("select count(*) from accounts where gender in ('MALE','FEMALE')").use {
                        it.next()
                        assertEquals(2, it.getInt(1))
                    }
                    for (table in listOf("customer_profiles", "provider_profiles")) {
                        statement.executeQuery("select count(*) from $table where setup_complete").use {
                            it.next()
                            assertEquals(2, it.getInt(1))
                        }
                    }
                    org.junit.jupiter.api.assertThrows<java.sql.SQLException> {
                        statement.execute("insert into accounts(id,gender) values (6,'OTHER')")
                    }
                }
            } finally {
                connection.rollback()
            }
        }
    }

    private fun registerCustomer(withDemographics: Boolean = true): AuthResult = authService.registerCustomer(
        RegistrationCommand("customer-${UUID.randomUUID()}@example.com", null, "correct-horse-battery-staple"), context,
    ).also { if (withDemographics) seedDemographics(it) }

    @Test
    fun `customer setup requires a valid birth date and gender before verification`() {
        val customer = registerCustomer(withDemographics = false)
        markEmailVerified(customer)
        val profile = customerProfileJson(customer, "Setup Customer", null, "en", "bole")
        val token = customer.accessToken
        val verification = "/api/v1/customers/me/verification/submissions"
        fun saveProfile(body: String) = mockMvc.put("/api/v1/customers/me/profile") {
            bearer(token)
            contentType = MediaType.APPLICATION_JSON
            content = body
        }

        saveProfile(profile).andExpect {
            status { isOk() }
            jsonPath("$.setupComplete") { value(false) }
        }
        multipartEvidence(verification, token, identity()).andExpect { status { isBadRequest() } }
        saveProfile(profile.dropLast(1) + ""","dateOfBirth":"2999-01-01","gender":"FEMALE"}""")
            .andExpect { status { isBadRequest() } }
        for (gender in listOf("INVALID", "OTHER", "NON_BINARY", "PREFER_NOT_TO_SAY")) {
            saveProfile(profile.dropLast(1) + ""","dateOfBirth":"1994-08-01","gender":"$gender"}""")
                .andExpect { status { isBadRequest() } }
        }
        saveProfile(profile.dropLast(1) + ""","dateOfBirth":"1994-08-01","gender":"FEMALE"}""")
            .andExpect {
                status { isOk() }
                jsonPath("$.setupComplete") { value(true) }
            }
        mockMvc.get("/api/v1/customers/me/profile") { bearer(token) }.andExpect {
            status { isOk() }
            jsonPath("$.dateOfBirth") { value("1994-08-01") }
            jsonPath("$.gender") { value("FEMALE") }
        }
        mockMvc.get("/api/v1/customers/me/onboarding") { bearer(token) }.andExpect {
            status { isOk() }
            jsonPath("$.requirements.dateOfBirthProvided") { value(true) }
            jsonPath("$.requirements.genderProvided") { value(true) }
        }
        submitEvidence(verification, token)
    }

    @Test
    fun `admin reviews multiple certificates and previous work before approving provider`() {
        val provider = registerProvider(withDemographics = false)
        val other = registerCustomer()
        val admin = createAdminAccessToken()
        markEmailVerified(provider)
        val profile = providerProfileJson("Residential plumbing and leak inspection")
        val token = provider.accessToken
        fun saveProfile(body: String) = mockMvc.put("/api/v1/providers/me/profile") {
            bearer(token)
            contentType = MediaType.APPLICATION_JSON
            content = body
        }
        saveProfile(profile).andExpect {
            status { isOk() }
            jsonPath("$.setupComplete") { value(false) }
        }
        saveProfile(profile.dropLast(1) + ""","dateOfBirth":"1990-02-05","gender":"MALE","qualifications":[{"title":"Plumbing license","issuer":"Trade school","awardedYear":2021}]}""")
            .andExpect {
                status { isOk() }
                jsonPath("$.setupComplete") { value(true) }
                jsonPath("$.gender") { value("MALE") }
            }
        val images = listOf("Tank installation", "Kitchen repair").map { title ->
            val response = mockMvc.multipart("/api/v1/providers/me/previous-work") {
                bearer(token)
                part(MockPart("title", title.toByteArray()))
                part(MockPart("description", "Completed safely".toByteArray()))
                part(multipartPart("file", "work.png", MediaType.IMAGE_PNG_VALUE, png))
            }.andExpect { status { isCreated() } }.andReturn().response.contentAsString
            JsonPath.read<String>(response, "$.imageUrl")
        }
        val evidence = identity() + listOf(
            Upload("certificate-1", "CERTIFICATE", pdf, "application/pdf"),
            Upload("certificate-2", "CERTIFICATE", pdf, "application/pdf"),
            Upload("portfolio-1", "PORTFOLIO", png),
            Upload("reference-1", "REFERENCE", pdf, "application/pdf"),
        )
        multipartEvidence("/api/v1/providers/me/verification/submissions", token, evidence).andExpect {
            status { isOk() }
            jsonPath("$.status") { value("PENDING") }
            jsonPath("$.submissions[0].evidence", hasSize<Any>(evidence.size))
            jsonPath("$.applicant") { doesNotExist() }
        }
        val verificationId = provider.verifications.single().id
        val adminPath = "/api/v1/admin/verifications/$verificationId"
        mockMvc.get(adminPath) { bearer(token) }.andExpect { status { isForbidden() } }
        val review = mockMvc.get(adminPath) { bearer(admin) }.andExpect {
            status { isOk() }
            jsonPath("$.applicant.fullName") { value("Provider Test") }
            jsonPath("$.applicant.dateOfBirth") { value("1990-02-05") }
            jsonPath("$.applicant.gender") { value("MALE") }
            jsonPath("$.applicant.providerProfile.qualifications[0].title") { value("Plumbing license") }
            jsonPath("$.applicant.providerProfile.previousWork", hasSize<Any>(2))
        }.andReturn().response.contentAsString
        val certificatePaths = JsonPath.read<List<String>>(review, "$.submissions[0].evidence[?(@.type == 'CERTIFICATE')].downloadPath")
        assertEquals(2, certificatePaths.size)
        for (path in certificatePaths) {
            mockMvc.get(path) { bearer(admin) }.andExpect { status { isOk() }; content { bytes(pdf) } }
            mockMvc.get(path) { bearer(other.accessToken) }.andExpect { status { isForbidden() } }
        }
        for (path in images) {
            mockMvc.get(path) { bearer(admin) }.andExpect { status { isOk() }; content { bytes(png) } }
            mockMvc.get(path) { bearer(other.accessToken) }.andExpect { status { isNotFound() } }
        }
        decide(admin, verificationId, "APPROVED", "Reviewed identity, certificates, and both work samples")
        assertTrue(providerEligibility.isMarketplaceEligible(provider.account.id))
    }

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
        val current = currentAttempt("customers", customer.accessToken)
        mockMvc.post("/api/v1/admin/verifications/${customer.verifications.single().id}/decision") {
            bearer(createAdminAccessToken())
            contentType = MediaType.APPLICATION_JSON
            content = """{"decision":"REJECTED","reason":"   ","submissionId":"$current"}"""
        }.andExpect { status { isBadRequest() } }
    }

    @Test
    fun `both upload routes reject unexpected parts and duplicate metadata without persisting evidence`() {
        val roles = listOf("customers" to registerCustomer(), "providers" to registerProvider())
        for ((role, applicant) in roles) {
            val root = "/api/v1/$role/me/verification"
            val documents = identity()
            multipartEvidence("$root/submissions", applicant.accessToken, documents, extraFile = true)
                .andExpect { status { isBadRequest() } }
            multipartEvidence("$root/submissions", applicant.accessToken, documents, duplicateMetadata = true)
                .andExpect { status { isBadRequest() } }
            assertUntouchedSubmission(applicant, root)
        }
    }

    @Test
    fun `provider PDFs are parsed before storage and earlier files are cleaned after invalid content`() {
        val provider = registerProvider()
        val root = "/api/v1/providers/me/verification"
        val invalidPdfs = listOf("%PDF-1.4\n%%EOF".toByteArray(), pdf.copyOf(pdf.size - 12), png)
        for (invalidPdf in invalidPdfs) {
            val documents = identity() + Upload("cv", "CV", invalidPdf, "application/pdf")
            multipartEvidence("$root/submissions", provider.accessToken, documents).andExpect {
                status { isBadRequest() }
                jsonPath("$.code") { value("INVALID_VERIFICATION_EVIDENCE") }
            }
            assertUntouchedSubmission(provider, root)
        }
        submitEvidence("$root/submissions", provider.accessToken, withSupport = true)
    }

    @Test
    fun `invalid descriptors and declared sizes are rejected without opening upload streams`() {
        val customer = registerCustomer()
        val front = EvidenceUpload("identity-front", "Valid Passport", "front.png", "image/png", 1) {
            error("Invalid uploads must not open evidence streams")
        }
        val oversizedSelfie = front.copy(identifier = "selfie", type = "SELFIE", sizeBytes = 5L * 1024 * 1024 + 1)
        assertFailsWith<InvalidVerificationEvidenceException> {
            verificationTrust.submit(customer.account.id, MarketplaceSubjectType.CUSTOMER, listOf(front))
        }
        assertFailsWith<UploadTooLargeException> {
            verificationTrust.submit(customer.account.id, MarketplaceSubjectType.CUSTOMER, listOf(front, oversizedSelfie))
        }
        assertUntouchedSubmission(customer, "/api/v1/customers/me/verification")
    }

    @Test
    fun `failed rollback deletion is persisted and retried without removing prior evidence`() {
        val customer = registerCustomer()
        val root = "/api/v1/customers/me/verification"
        val historical = submitEvidence("$root/submissions", customer.accessToken)
        val verificationId = customer.verifications.single().id
        decide(createAdminAccessToken(), verificationId, "REJECTED", "Rescan the document.")
        val written = mutableListOf<String>()
        doAnswer { call ->
            written += call.getArgument<String>(0)
            call.callRealMethod()
            if (written.size == 2) throw ProtectedStorageUnavailableException()
            null
        }.`when`(storage).put(anyString(), any(ByteArray::class.java) ?: byteArrayOf(), anyString())
        var failures = 0
        doAnswer { call ->
            if (call.getArgument<String>(0) == written.first() && failures++ == 0) throw ProtectedStorageUnavailableException()
            call.callRealMethod()
        }.`when`(storage).delete(anyString())
        multipartEvidence("$root/submissions", customer.accessToken, identity()).andExpect { status { isServiceUnavailable() } }
        assertTrue(Files.exists(Path.of("build/test-protected", written.first())))
        assertFalse(Files.exists(Path.of("build/test-protected", written.last())))
        assertEquals(1, outstandingUploads(verificationId))
        makeRecoveryDue(verificationId)
        uploadRecovery.reconcileDue()
        uploadRecovery.reconcileDue()
        assertEquals(0, outstandingUploads(verificationId))
        assertTrue(written.none { Files.exists(Path.of("build/test-protected", it)) })
        mockMvc.get("/api/v1/verifications/evidence/$historical/content") { bearer(customer.accessToken) }
            .andExpect { status { isOk() }; content { bytes(png) } }
        mockMvc.get(root) { bearer(customer.accessToken) }.andExpect {
            jsonPath("$.status") { value("REJECTED") }
            jsonPath("$.submissions", hasSize<Any>(1))
        }
    }

    @Test
    fun `reconciliation checks committed metadata before deleting an uncertain upload`() {
        val customer = registerCustomer()
        val verificationId = customer.verifications.single().id
        val (committed, orphan, unrelated) = uploadRecovery.reserve(verificationId, 3)
        for (item in listOf(committed, orphan, unrelated)) {
            storage.put(item.storageKey, png, "image/png")
        }
        protectedObjectStore.save(ProtectedObject(committed.objectId, committed.storageKey, customer.account.id, clock.instant()))
        jdbc.update("delete from verification_upload_recovery where object_id = ?", unrelated.objectId)
        makeRecoveryDue(verificationId)
        uploadRecovery.reconcileDue()
        uploadRecovery.reconcileDue()
        assertEquals(1, outstandingUploads(verificationId))
        assertTrue(Files.exists(Path.of("build/test-protected", committed.storageKey)))
        assertFalse(Files.exists(Path.of("build/test-protected", orphan.storageKey)))
        assertTrue(Files.exists(Path.of("build/test-protected", unrelated.storageKey)))
    }

    @Test
    fun `authoritative attempt survives failed uploads and timestamp reversal or ties`() {
        for (moveClockBackward in listOf(true, false)) {
            val customer = registerCustomer()
            val root = "/api/v1/customers/me/verification"
            val verificationId = customer.verifications.single().id
            val admin = createAdminAccessToken()
            submitEvidence("$root/submissions", customer.accessToken)
            val first = currentAttempt("customers", customer.accessToken)
            decide(admin, verificationId, "REJECTED", "Retake the document.")

            multipartEvidence("$root/submissions", customer.accessToken, identity().let {
                listOf(it.first(), Upload("selfie", "SELFIE", byteArrayOf(1, 2, 3)))
            }).andExpect { status { isBadRequest() } }
            mockMvc.get(root) { bearer(customer.accessToken) }.andExpect {
                jsonPath("$.status") { value("REJECTED") }
                jsonPath("$.currentSubmissionId") { value(first) }
                jsonPath("$.submissions", hasSize<Any>(1))
            }

            if (moveClockBackward) {
                jdbc.update("update verification_submissions set submitted_at = current_timestamp + interval '1 hour' where id = ?", UUID.fromString(first))
            }
            submitEvidence("$root/submissions", customer.accessToken)
            val second = currentAttempt("customers", customer.accessToken)
            if (!moveClockBackward) {
                jdbc.update(
                    "update verification_submissions set submitted_at = (select submitted_at from verification_submissions where id = ?) where id = ?",
                    UUID.fromString(second), UUID.fromString(first),
                )
            }
            assertNotEquals(first, second)
            val decisionPath = "/api/v1/admin/verifications/$verificationId/decision"
            mockMvc.post(decisionPath) {
                bearer(admin)
                contentType = MediaType.APPLICATION_JSON
                content = """{"decision":"APPROVED","reason":"Reviewed document","submissionId":"$first"}"""
            }.andExpect { status { isConflict() } }
            mockMvc.get(root) { bearer(customer.accessToken) }.andExpect {
                jsonPath("$.status") { value("PENDING") }
                jsonPath("$.currentSubmissionId") { value(second) }
                jsonPath("$.submissions[0].id") { value(second) }
            }
            decide(admin, verificationId, "APPROVED", "Reviewed replacement.")
        }
    }

    @Test
    fun `reconciliation retains responsibility after a delayed remote write`() {
        val customer = registerCustomer()
        val root = "/api/v1/customers/me/verification"
        val historical = submitEvidence("$root/submissions", customer.accessToken)
        val verificationId = customer.verifications.single().id
        decide(createAdminAccessToken(), verificationId, "REJECTED", "Retake the document.")
        var delayedWrite: (() -> Unit)? = null
        lateinit var delayedKey: String
        doAnswer { call ->
            delayedKey = call.getArgument(0)
            val content = call.getArgument<ByteArray>(1)
            val mediaType = call.getArgument<String>(2)
            assertEquals("image/png", mediaType)
            val file = Path.of("build/test-protected", delayedKey)
            delayedWrite = {
                Files.createDirectories(file.parent)
                Files.write(file, content)
            }
            throw ProtectedObjectWriteOutcomeUnknownException()
        }.`when`(storage).put(anyString(), any(ByteArray::class.java) ?: byteArrayOf(), anyString())

        multipartEvidence("$root/submissions", customer.accessToken, identity()).andExpect { status { isServiceUnavailable() } }
        val delayedFile = Path.of("build/test-protected", delayedKey)
        assertFalse(Files.exists(delayedFile))
        assertEquals(1, outstandingUploads(verificationId))
        assertEquals("UNCERTAIN", jdbc.queryForObject(
            "select write_state from verification_upload_recovery where verification_id = ?", String::class.java, verificationId,
        ))
        assertNotNull(delayedWrite).invoke()
        assertTrue(Files.exists(delayedFile))
        makeRecoveryDue(verificationId)
        uploadRecovery.reconcileDue()
        assertFalse(Files.exists(delayedFile))
        assertEquals(1, outstandingUploads(verificationId))
        mockMvc.get("/api/v1/verifications/evidence/$historical/content") { bearer(customer.accessToken) }
            .andExpect { status { isOk() }; content { bytes(png) } }
    }

    @Test
    fun `reconciliation removes a delayed write after an apparently successful S3 upload rolls back`() {
        val customer = registerCustomer()
        val root = "/api/v1/customers/me/verification"
        val historical = submitEvidence("$root/submissions", customer.accessToken)
        val verificationId = customer.verifications.single().id
        decide(createAdminAccessToken(), verificationId, "REJECTED", "Retake the document.")

        // Exercise S3 recovery classification while storing synthetic bytes locally.
        doReturn("supabase-s3").`when`(storageProperties).backend
        val written = linkedMapOf<Path, ByteArray>()
        doAnswer { call ->
            call.callRealMethod()
            written[Path.of("build/test-protected", call.getArgument<String>(0))] = call.getArgument<ByteArray>(1)
            null
        }.`when`(storage).put(anyString(), any(ByteArray::class.java) ?: byteArrayOf(), anyString())
        doAnswer { call ->
            assertEquals(2, written.size)
            assertTrue(written.keys.all { Files.exists(it) })
            call.callRealMethod()
            throw DataIntegrityViolationException("Simulated evidence persistence failure after successful PUTs")
        }.`when`(evidenceStore).saveAll(anyList<VerificationEvidence>())

        multipartEvidence("$root/submissions", customer.accessToken, identity()).andExpect { status { isConflict() } }
        assertTrue(written.keys.none { Files.exists(it) })
        assertEquals(listOf("UNCERTAIN", "UNCERTAIN"), jdbc.queryForList(
            "select write_state from verification_upload_recovery where verification_id = ?", String::class.java, verificationId,
        ))

        // The first SDK attempt lands after rollback deleted the successful retry's bytes.
        val (delayedFile, bytes) = written.entries.first()
        Files.write(delayedFile, bytes)
        assertTrue(Files.exists(delayedFile))
        makeRecoveryDue(verificationId)
        uploadRecovery.reconcileDue()
        assertFalse(Files.exists(delayedFile))
        assertEquals(2, outstandingUploads(verificationId))
        mockMvc.get("/api/v1/verifications/evidence/$historical/content") { bearer(customer.accessToken) }
            .andExpect { status { isOk() }; content { bytes(png) } }
    }

    @Test
    fun `V28 upgrade backfills only unambiguous authoritative timestamps`() {
        val schema = "verification_upgrade"
        val migration = Flyway.configure().dataSource(dataSource).defaultSchema(schema)
        migration.target("28").load().migrate()
        try {
            for ((email, ambiguous) in listOf("distinct@test.invalid" to false, "equal@test.invalid" to true)) {
                val account = UUID.randomUUID()
                val verification = UUID.randomUUID()
                val current = UUID.randomUUID()
                jdbc.update(
                    "insert into $schema.accounts (id, email, status, created_at, updated_at) values (?, ?, 'ACTIVE', now(), now())",
                    account, email,
                )
                jdbc.update(
                    """insert into $schema.marketplace_verifications
                        (id, account_id, subject_role, status, submitted_at, created_at, updated_at)
                        values (?, ?, 'CUSTOMER', 'PENDING', timestamp with time zone '2026-01-01 00:00:00+00', now(), now())""",
                    verification, account,
                )
                val otherDay = if (ambiguous) "01" else "02"
                jdbc.update(
                    """insert into $schema.verification_submissions (id, verification_id, submitted_at)
                        values (?, ?, timestamp with time zone '2026-01-01 00:00:00+00'),
                        (?, ?, timestamp with time zone '2026-01-$otherDay 00:00:00+00')""",
                    current, verification, UUID.randomUUID(), verification,
                )
                if (!ambiguous) {
                    jdbc.update("insert into $schema.verification_upload_recovery values (?, ?, now())", current, verification)
                }
            }
            Flyway.configure().dataSource(dataSource).defaultSchema(schema).load().migrate()
            val backfilled = jdbc.queryForObject(
                """select v.current_submission_id = r.object_id and r.write_state = 'RESERVED'
                    from $schema.marketplace_verifications v join $schema.verification_upload_recovery r on r.verification_id = v.id""",
                Boolean::class.java,
            )
            assertEquals(true, backfilled)
            assertEquals(1, jdbc.queryForObject(
                "select count(*) from $schema.marketplace_verifications where current_submission_id is null", Int::class.java,
            ))
        } finally {
            jdbc.execute("drop schema $schema cascade")
        }
    }

    private fun outstandingUploads(verificationId: UUID): Int? =
        jdbc.queryForObject("select count(*) from verification_upload_recovery where verification_id = ?", Int::class.java, verificationId)

    private fun makeRecoveryDue(verificationId: UUID) {
        jdbc.update("update verification_upload_recovery set retry_at = current_timestamp - interval '1 minute' where verification_id = ?", verificationId)
    }

    private fun assertUntouchedSubmission(applicant: AuthResult, root: String) {
        assertEquals(0, outstandingUploads(applicant.verifications.single().id))
        assertEquals(0, jdbc.queryForObject(
            "select count(*) from protected_objects where created_by = ?", Int::class.java, applicant.account.id,
        ))
        mockMvc.get(root) { bearer(applicant.accessToken) }.andExpect {
            jsonPath("$.status") { value("PENDING") }
            jsonPath("$.submittedAt") { doesNotExist() }
            jsonPath("$.submissions", hasSize<Any>(0))
        }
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

    private fun registerProvider(withDemographics: Boolean = true): AuthResult = authService.registerServiceProvider(
        RegistrationCommand("provider-${UUID.randomUUID()}@example.com", null, "correct-horse-battery-staple"), context,
    ).also { if (withDemographics) seedDemographics(it) }

    private fun seedDemographics(result: AuthResult) {
        val account = accountStore.findById(result.account.id)!!
        accountStore.save(account.copy(dateOfBirth = LocalDate.parse("1995-04-12"), gender = AccountGender.FEMALE))
    }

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
    private val pdf = ByteArrayOutputStream().also { bytes ->
        PDDocument().use { document ->
            document.addPage(PDPage())
            document.save(bytes)
        }
    }.toByteArray()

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
        extraFile: Boolean = false,
        duplicateMetadata: Boolean = false,
        method: String = "POST",
    ) = mockMvc.multipart(path) {
        this.with { request -> request.apply { this.method = method } }
        val descriptors = evidence.joinToString(",") { """{"identifier":"${it.identifier}","type":"${it.type}"}""" }
        val metadata = """{"evidence":[$descriptors]$extraMetadata}""".toByteArray()
        part(multipartPart("metadata", "metadata.json", MediaType.APPLICATION_JSON_VALUE, metadata))
        if (duplicateMetadata) part(multipartPart("metadata", "second.json", MediaType.APPLICATION_JSON_VALUE, metadata))
        files.forEach { part(multipartPart("files", it.filename, it.mediaType, it.bytes)) }
        if (extraFile) part(multipartPart("additional", "additional.png", "image/png", png))
        token?.let { bearer(it) }
    }

    private fun multipartPart(name: String, filename: String, mediaType: String, content: ByteArray) =
        MockPart(name, filename, content).apply { headers.contentType = MediaType.parseMediaType(mediaType) }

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
        val detail = mockMvc.get("/api/v1/admin/verifications/$verificationId") { bearer(adminToken) }
            .andExpect { status { isOk() } }.andReturn().response.contentAsString
        val submissionId = JsonPath.read<String>(detail, "$.currentSubmissionId")
        mockMvc.post("/api/v1/admin/verifications/$verificationId/decision") {
            bearer(adminToken)
            contentType = MediaType.APPLICATION_JSON
            content = """{"decision":"$decision","reason":"$reason","submissionId":"$submissionId"}"""
        }.andExpect {
            status { isOk() }
            jsonPath("$.status") { value(decision) }
            jsonPath("$.reviewerAdminId") { exists() }
            jsonPath("$.reviewedAt") { exists() }
        }
    }

    private fun currentAttempt(role: String, token: String): String =
        JsonPath.read(mockMvc.get("/api/v1/$role/me/verification") { bearer(token) }
            .andExpect { status { isOk() } }.andReturn().response.contentAsString, "$.currentSubmissionId")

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
