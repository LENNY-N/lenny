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
import com.skilledservices.platform.identity.domain.PasswordHashPort
import com.skilledservices.platform.marketplace.domain.ProviderCategoryAssignment
import com.skilledservices.platform.marketplace.domain.ProviderCategoryStore
import com.skilledservices.platform.profiles.domain.CustomerProfileStore
import com.skilledservices.platform.profiles.domain.MarketplaceVerificationStatus
import com.skilledservices.platform.profiles.domain.MarketplaceVerificationStore
import com.skilledservices.platform.profiles.domain.ProviderProfileStore
import com.skilledservices.platform.shared.storage.ProtectedObjectStore
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.testcontainers.service.connection.ServiceConnection
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc
import org.springframework.http.HttpMethod
import org.springframework.http.MediaType
import org.springframework.mock.web.MockMultipartFile
import org.springframework.test.context.TestPropertySource
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.MockHttpServletRequestDsl
import org.springframework.test.web.servlet.delete
import org.springframework.test.web.servlet.get
import org.springframework.test.web.servlet.put
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.content
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.status
import org.testcontainers.junit.jupiter.Container
import org.testcontainers.junit.jupiter.Testcontainers
import org.testcontainers.postgresql.PostgreSQLContainer
import java.awt.Color
import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import java.nio.file.Files
import java.nio.file.Path
import java.time.Clock
import java.util.UUID
import javax.imageio.ImageIO
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

@SpringBootTest
@AutoConfigureMockMvc
@Testcontainers
@TestPropertySource(properties = [
    "platform.protected-storage.local-root=build/test-profile-photos",
    "platform.protected-storage.max-file-size-bytes=1024",
])
class ProfilePhotoPostgresIntegrationTest {
    @Autowired lateinit var mockMvc: MockMvc
    @Autowired lateinit var authService: AuthService
    @Autowired lateinit var accounts: AccountStore
    @Autowired lateinit var passwordHash: PasswordHashPort
    @Autowired lateinit var customerProfiles: CustomerProfileStore
    @Autowired lateinit var providerProfiles: ProviderProfileStore
    @Autowired lateinit var protectedObjects: ProtectedObjectStore
    @Autowired lateinit var verifications: MarketplaceVerificationStore
    @Autowired lateinit var providerCategories: ProviderCategoryStore
    @Autowired lateinit var clock: Clock

    private val client = ClientContext("profile-photo-test", "127.0.0.1")

    @Test
    fun `customer can validate replace download and remove an owned profile photo`() {
        val customer = registerCustomer()
        markEmailVerified(customer)
        mockMvc.put("/api/v1/customers/me/profile") {
            bearer(customer.accessToken)
            contentType = MediaType.APPLICATION_JSON
            content = """{"fullName":"Sara Tadesse","email":"${customer.account.email}","phone":null,"preferredLanguage":"en","serviceAreaId":"bole"}"""
        }.andExpect {
            status { isOk() }
            jsonPath("$.profilePhotoUrl") { value(null) }
        }

        upload(null, "image.png", MediaType.IMAGE_PNG_VALUE, png(Color.BLUE))
            .andExpect(status().isUnauthorized)
        upload(customer.accessToken, "note.png", MediaType.IMAGE_PNG_VALUE, "not-an-image".toByteArray())
            .andExpect(status().isBadRequest)
            .andExpect(jsonPath("$.code").value("PROFILE_PHOTO_INVALID"))
        upload(customer.accessToken, "photo.gif", MediaType.IMAGE_GIF_VALUE, png(Color.BLUE))
            .andExpect(status().isUnsupportedMediaType)
            .andExpect(jsonPath("$.code").value("PROFILE_PHOTO_UNSUPPORTED_TYPE"))
        upload(customer.accessToken, "large.png", MediaType.IMAGE_PNG_VALUE, ByteArray(1025))
            .andExpect(status().`is`(413))
            .andExpect(jsonPath("$.code").value("PROFILE_PHOTO_TOO_LARGE"))

        val firstBytes = png(Color.BLUE)
        val firstResponse = upload(customer.accessToken, "first.png", MediaType.IMAGE_PNG_VALUE, firstBytes)
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.profilePhotoUrl").value(org.hamcrest.Matchers.startsWith("/api/v1/me/profile-photo?v=")))
            .andExpect(content().string(org.hamcrest.Matchers.not(org.hamcrest.Matchers.containsString("profile-photos/"))))
            .andReturn().response.contentAsString
        val firstUrl = JsonPath.read<String>(firstResponse, "$.profilePhotoUrl")
        val firstObjectId = assertNotNull(customerProfiles.findByAccountId(customer.account.id)?.profilePhotoObjectId)
        val firstObject = assertNotNull(protectedObjects.findById(firstObjectId))

        val otherCustomer = registerCustomer()
        markEmailVerified(otherCustomer)
        mockMvc.put("/api/v1/customers/me/profile") {
            bearer(otherCustomer.accessToken)
            contentType = MediaType.APPLICATION_JSON
            content = """{"fullName":"Other Customer","email":"${otherCustomer.account.email}","phone":null,"preferredLanguage":"en","serviceAreaId":"yeka"}"""
        }.andExpect { status { isOk() } }
        mockMvc.get(firstUrl) { bearer(otherCustomer.accessToken) }
            .andExpect { status { isNotFound() } }

        mockMvc.get("/api/v1/customers/me/profile") { bearer(customer.accessToken) }
            .andExpect {
                status { isOk() }
                jsonPath("$.profilePhotoUrl") { value(firstUrl) }
            }
        mockMvc.get(firstUrl) { bearer(customer.accessToken) }
            .andExpect {
                status { isOk() }
                content { contentType(MediaType.IMAGE_PNG) }
                content { bytes(firstBytes) }
                header { string("Cache-Control", "no-store") }
            }

        val secondBytes = png(Color.RED)
        upload(customer.accessToken, "second.png", MediaType.IMAGE_PNG_VALUE, secondBytes)
            .andExpect(status().isOk)
        val secondObjectId = assertNotNull(customerProfiles.findByAccountId(customer.account.id)?.profilePhotoObjectId)
        assertNotEquals(firstObjectId, secondObjectId)
        mockMvc.get(firstUrl) { bearer(customer.accessToken) }
            .andExpect { status { isNotFound() } }
        assertTrue(protectedObjects.findById(firstObjectId) == null)
        assertFalse(Files.exists(Path.of("build/test-profile-photos").resolve(firstObject.storageKey)))
        assertNotNull(protectedObjects.findById(secondObjectId))

        mockMvc.delete("/api/v1/me/profile-photo") { bearer(customer.accessToken) }
            .andExpect { status { isNoContent() } }
        assertTrue(customerProfiles.findByAccountId(customer.account.id)?.profilePhotoObjectId == null)
        assertTrue(protectedObjects.findById(secondObjectId) == null)
        mockMvc.get("/api/v1/me/profile-photo") { bearer(customer.accessToken) }
            .andExpect {
                status { isNotFound() }
                jsonPath("$.code") { value("PROFILE_PHOTO_NOT_FOUND") }
            }
        mockMvc.delete("/api/v1/me/profile-photo") { bearer(customer.accessToken) }
            .andExpect { status { isNoContent() } }
    }

    @Test
    fun `only an approved discoverable provider photo is publicly delivered without private contacts`() {
        val provider = registerProvider()
        markEmailVerified(provider)
        mockMvc.put("/api/v1/providers/me/profile") {
            bearer(provider.accessToken)
            contentType = MediaType.APPLICATION_JSON
            content = """{"fullName":"Abel Tesfaye","email":"${provider.account.email}","phone":null,"professionalDescription":"Experienced residential plumbing professional","skills":["Plumbing"],"experienceYears":5,"serviceArea":"Bole","pricingSummary":"Pricing agreed after inspection","portfolioSummary":"Residential plumbing work"}"""
        }.andExpect { status { isOk() } }

        val photo = png(Color.GREEN)
        val uploadResponse = upload(provider.accessToken, "provider.png", MediaType.IMAGE_PNG_VALUE, photo)
            .andExpect(status().isOk)
            .andReturn().response.contentAsString
        val privateUrl = JsonPath.read<String>(uploadResponse, "$.profilePhotoUrl")
        assertTrue(privateUrl.startsWith("/api/v1/me/profile-photo?v="))

        mockMvc.get("/api/v1/providers/${provider.account.id}")
            .andExpect { status { isNotFound() } }
        mockMvc.get("/api/v1/providers/${provider.account.id}/profile-photo")
            .andExpect { status { isNotFound() } }

        approve(provider)
        providerCategories.replace(
            provider.account.id,
            listOf(ProviderCategoryAssignment(provider.account.id, PLUMBING_CATEGORY_ID, clock.instant())),
        )
        val objectId = assertNotNull(providerProfiles.findByAccountId(provider.account.id)?.profilePhotoObjectId)
        val publicUrl = "/api/v1/providers/${provider.account.id}/profile-photo?v=$objectId"
        mockMvc.get("/api/v1/providers/${provider.account.id}")
            .andExpect {
                status { isOk() }
                jsonPath("$.profilePhotoAvailable") { value(true) }
                jsonPath("$.profilePhotoUrl") { value(publicUrl) }
                jsonPath("$.email") { doesNotExist() }
                jsonPath("$.phone") { doesNotExist() }
            }
        mockMvc.get(publicUrl)
            .andExpect {
                status { isOk() }
                content { contentType(MediaType.IMAGE_PNG) }
                content { bytes(photo) }
                header { string("Cache-Control", org.hamcrest.Matchers.containsString("public")) }
            }
    }

    @Test
    fun `openapi documents profile photo upload and delivery contracts`() {
        val openApi = mockMvc.get("/v3/api-docs")
            .andExpect {
                status { isOk() }
                jsonPath("$.paths['/api/v1/me/profile-photo'].put.requestBody.content['multipart/form-data'].schema.properties.file.format") {
                    value("binary")
                }
                jsonPath("$.paths['/api/v1/me/profile-photo'].delete.responses['204']") { exists() }
                jsonPath("$.paths['/api/v1/providers/{providerId}/profile-photo'].get") { exists() }
            }
            .andReturn().response.contentAsString
        val snapshotDirectory = Path.of("build", "generated-openapi")
        Files.createDirectories(snapshotDirectory)
        Files.writeString(snapshotDirectory.resolve("openapi.json"), openApi)
    }

    private fun upload(token: String?, filename: String, contentType: String, bytes: ByteArray) =
        mockMvc.perform(
            multipart(HttpMethod.PUT, "/api/v1/me/profile-photo")
                .file(MockMultipartFile("file", filename, contentType, bytes))
                .apply { if (token != null) header("Authorization", "Bearer $token") },
        )

    private fun png(color: Color): ByteArray {
        val image = BufferedImage(2, 2, BufferedImage.TYPE_INT_RGB)
        val graphics = image.createGraphics()
        graphics.color = color
        graphics.fillRect(0, 0, image.width, image.height)
        graphics.dispose()
        return ByteArrayOutputStream().use { output ->
            check(ImageIO.write(image, "png", output))
            output.toByteArray()
        }
    }

    private fun registerCustomer() = authService.registerCustomer(
        RegistrationCommand("customer-${UUID.randomUUID()}@example.com", null, "correct-horse-battery-staple"),
        client,
    )

    private fun registerProvider() = authService.registerServiceProvider(
        RegistrationCommand("provider-${UUID.randomUUID()}@example.com", null, "correct-horse-battery-staple"),
        client,
    )

    private fun markEmailVerified(result: AuthResult) {
        val account = accounts.findById(result.account.id)!!
        accounts.save(account.copy(emailVerified = true, updatedAt = clock.instant()))
    }

    private fun approve(provider: AuthResult) {
        val now = clock.instant()
        val admin = accounts.save(
            Account(
                id = UUID.randomUUID(),
                email = "admin-${UUID.randomUUID()}@example.com",
                phone = null,
                passwordHash = passwordHash.hash("admin-password-value"),
                status = AccountStatus.ACTIVE,
                roles = setOf(AccountRole.ADMIN),
                emailVerified = true,
                phoneVerified = false,
                credentialVersion = 1,
                createdAt = now,
                updatedAt = now,
            ),
        )
        val current = provider.verifications.single()
        verifications.save(
            current.copy(
                status = MarketplaceVerificationStatus.APPROVED,
                submittedAt = now,
                reviewedAt = now,
                reviewerAdminId = admin.id,
                decisionNote = "Profile photo integration test approval",
                updatedAt = now,
            ),
        )
    }

    private fun MockHttpServletRequestDsl.bearer(token: String) {
        header("Authorization", "Bearer $token")
    }

    companion object {
        private val PLUMBING_CATEGORY_ID = UUID.fromString("10000000-0000-4000-8000-000000000001")

        @Container
        @ServiceConnection
        @JvmStatic
        val postgres = PostgreSQLContainer("postgres:17-alpine")
    }
}
