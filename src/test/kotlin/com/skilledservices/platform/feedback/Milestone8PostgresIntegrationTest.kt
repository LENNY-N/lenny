package com.skilledservices.platform.feedback

import com.jayway.jsonpath.JsonPath
import com.skilledservices.platform.identity.domain.*
import com.skilledservices.platform.marketplace.application.*
import com.skilledservices.platform.marketplace.domain.AiSuggestionUnavailableException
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
import org.springframework.http.HttpMethod
import org.springframework.http.MediaType
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.mock.web.MockMultipartFile
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart
import org.springframework.test.web.servlet.get
import org.springframework.test.web.servlet.post
import org.testcontainers.junit.jupiter.Container
import org.testcontainers.junit.jupiter.Testcontainers
import org.testcontainers.postgresql.PostgreSQLContainer
import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import javax.imageio.ImageIO
import java.time.Instant
import java.time.OffsetDateTime
import java.util.UUID
import kotlin.test.assertContains
import kotlin.test.assertEquals

@SpringBootTest
@AutoConfigureMockMvc
@Testcontainers
@Import(Milestone8PostgresIntegrationTest.AiTestConfiguration::class)
class Milestone8PostgresIntegrationTest {
    @Autowired lateinit var mockMvc: MockMvc
    @Autowired lateinit var jdbc: JdbcTemplate
    @Autowired lateinit var accounts: AccountStore
    @Autowired lateinit var tokens: AccessTokenPort
    @Autowired lateinit var fakeAi: FakeCategorySuggestionPort

    @BeforeEach
    fun resetAi() { fakeAi.response = RawCategorySuggestion(null, null, null); fakeAi.unavailable = false }

    @Test
    fun `reciprocal feedback requires completed booking aggregates provider ratings and preserves moderated evidence`() {
        val fixture = fixture(completed = true)
        val unrelated = rawAccount(AccountRole.CUSTOMER)
        val pending = fixture(completed = false)

        mockMvc.post("/api/v1/customers/me/bookings/${pending.booking}/provider-feedback") {
            bearer(pending.customer); json("""{"rating":5,"comment":"Too early"}""")
        }.andExpect { status { isForbidden() }; jsonPath("$.code") { value("FEEDBACK_NOT_ALLOWED") } }
        mockMvc.post("/api/v1/customers/me/bookings/${fixture.booking}/provider-feedback") {
            bearer(unrelated); json("""{"rating":5}""")
        }.andExpect { status { isForbidden() } }
        mockMvc.post("/api/v1/customers/me/bookings/${fixture.booking}/provider-feedback") {
            bearer(fixture.customer); json("""{"rating":0}""")
        }.andExpect { status { isBadRequest() } }

        val created = mockMvc.post("/api/v1/customers/me/bookings/${fixture.booking}/provider-feedback") {
            bearer(fixture.customer); json("""{"rating":5,"comment":"Excellent completed service."}""")
        }.andExpect { status { isCreated() }; jsonPath("$.direction") { value("CUSTOMER_TO_PROVIDER") } }
            .andReturn().response.contentAsString
        val feedbackId = UUID.fromString(JsonPath.read(created, "$.id"))
        mockMvc.post("/api/v1/customers/me/bookings/${fixture.booking}/provider-feedback") {
            bearer(fixture.customer); json("""{"rating":4}""")
        }.andExpect { status { isConflict() }; jsonPath("$.code") { value("FEEDBACK_ALREADY_EXISTS") } }
        mockMvc.post("/api/v1/providers/me/bookings/${fixture.booking}/customer-feedback") {
            bearer(fixture.provider); json("""{"rating":2,"comment":"Ease of working with feedback."}""")
        }.andExpect { status { isCreated() }; jsonPath("$.direction") { value("PROVIDER_TO_CUSTOMER") } }

        mockMvc.get("/api/v1/providers/${fixture.provider}")
            .andExpect { status { isOk() }; jsonPath("$.averageRating") { value(5.0) }; jsonPath("$.ratingCount") { value(1) } }
        mockMvc.get("/api/v1/providers?minRating=4&sort=rating,desc&page=0&size=20")
            .andExpect { status { isOk() }; jsonPath("$.items[?(@.providerId == '${fixture.provider}')].ratingCount") { value(1) } }
        mockMvc.get("/api/v1/providers/${fixture.provider}/reviews?page=0&size=20")
            .andExpect {
                status { isOk() }; jsonPath("$.totalItems") { value(1) }; jsonPath("$.items[0].reviewerLabel") { value("Verified customer") }
                jsonPath("$.items[0].raterAccountId") { doesNotExist() }; jsonPath("$.items[0].bookingId") { doesNotExist() }
            }
        mockMvc.get("/api/v1/providers/${pending.provider}")
            .andExpect { status { isOk() }; jsonPath("$.averageRating") { doesNotExist() }; jsonPath("$.ratingCount") { value(0) } }

        mockMvc.post("/api/v1/admin/feedback/$feedbackId/moderation") {
            bearer(fixture.admin); json("""{"visible":false,"reason":"Public content moderation policy"}""")
        }.andExpect { status { isOk() }; jsonPath("$.visible") { value(false) }; jsonPath("$.rating") { value(5) } }
        mockMvc.get("/api/v1/providers/${fixture.provider}/reviews?page=0&size=20")
            .andExpect { status { isOk() }; jsonPath("$.totalItems") { value(0) } }
        assertEquals(1L, jdbc.queryForObject("select count(*) from booking_feedback where id=?", Long::class.java, feedbackId))
    }

    @Test
    fun `both review authors have protected names and photos in received reviews`() {
        val f = fixture(completed = true)
        jdbc.update(
            """
            insert into customer_profiles(account_id,full_name,service_area,service_area_id,preferred_language,setup_complete,created_at,updated_at)
            values (?,'Test Customer','Bole','bole','EN',true,now(),now())
            """.trimIndent(), f.customer,
        )
        jdbc.update("update provider_profiles set full_name='Test Provider' where account_id=?", f.provider)
        val png = ByteArrayOutputStream().apply {
            ImageIO.write(BufferedImage(2, 2, BufferedImage.TYPE_INT_RGB), "png", this)
        }.toByteArray()
        listOf(f.customer, f.provider).forEach { accountId ->
            mockMvc.perform(multipart(HttpMethod.PUT, "/api/v1/me/profile-photo")
                .file(MockMultipartFile("file", "profile.png", "image/png", png))
                .header("Authorization", "Bearer ${access(accountId)}"))
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.status().isOk)
        }

        mockMvc.post("/api/v1/customers/me/bookings/${f.booking}/provider-feedback") {
            bearer(f.customer); json("""{"rating":5,"comment":"ሥራው በጣም ጥሩ ነበር።"}""")
        }.andExpect { status { isCreated() }; jsonPath("$.reviewer.displayName") { value("Test Customer") } }
        mockMvc.post("/api/v1/providers/me/bookings/${f.booking}/customer-feedback") {
            bearer(f.provider); json("""{"rating":4,"comment":"አብሮ ለመሥራት ቀላል ነበር።"}""")
        }.andExpect { status { isCreated() }; jsonPath("$.reviewer.displayName") { value("Test Provider") } }

        val stranger = rawAccount(AccountRole.CUSTOMER)
        val customerReview = receivedReview(f.provider, "Test Customer", "CUSTOMER")
        val providerReview = receivedReview(f.customer, "Test Provider", "SERVICE_PROVIDER")
        assertEquals("ሥራው በጣም ጥሩ ነበር።", JsonPath.read<String>(customerReview, "$.items[0].comment"))
        assertEquals("አብሮ ለመሥራት ቀላል ነበር።", JsonPath.read<String>(providerReview, "$.items[0].comment"))
        listOf(f.provider to customerReview, f.customer to providerReview).forEach { (viewer, review) ->
            val photo = JsonPath.read<String>(review, "$.items[0].reviewer.profilePhotoUrl")
            mockMvc.get(photo) { bearer(viewer) }.andExpect {
                status { isOk() }
                header { string("Cache-Control", "no-store") }
                content { contentType(MediaType.IMAGE_PNG); bytes(png) }
            }
            mockMvc.get(photo).andExpect { status { isUnauthorized() } }
        }
        val customerPhoto = JsonPath.read<String>(customerReview, "$.items[0].reviewer.profilePhotoUrl")
        val providerPhoto = JsonPath.read<String>(providerReview, "$.items[0].reviewer.profilePhotoUrl")
        mockMvc.get(customerPhoto) { bearer(stranger) }.andExpect {
            status { isOk() }
            header { string("Cache-Control", "no-store") }
            content { bytes(png) }
        }
        mockMvc.get(providerPhoto) { bearer(stranger) }.andExpect { status { isNotFound() } }
        mockMvc.get("/api/v1/me/reviews") { bearer(stranger) }.andExpect {
            status { isOk() }; jsonPath("$.totalItems") { value(0) }
        }
        val providerReviewsPath = "/api/v1/providers/${f.provider}/reviews"
        val providerReviewSchema = "$.components.schemas.PublicProviderReviewResponse.properties"
        val customerReviewSchema = "$.components.schemas.CustomerReviewResponse.properties"
        mockMvc.get("/v3/api-docs").andExpect {
            status { isOk() }
            jsonPath("$providerReviewSchema.customerId") { exists() }
            jsonPath("$providerReviewSchema.customerName") { exists() }
            jsonPath("$providerReviewSchema.reviewerName") { exists() }
            jsonPath("$providerReviewSchema.profilePhotoUrl") { exists() }
            jsonPath("$customerReviewSchema.providerId") { exists() }
            jsonPath("$customerReviewSchema.providerName") { exists() }
            jsonPath("$customerReviewSchema.reviewerName") { exists() }
            jsonPath("$customerReviewSchema.profilePhotoUrl") { exists() }
        }
        mockMvc.get(providerReviewsPath).andExpect {
            status { isOk() }
            jsonPath("$.items[0].reviewerLabel") { value("Verified customer") }
            jsonPath("$.items[0].reviewer") { doesNotExist() }
            jsonPath("$.items[0].customerId") { doesNotExist() }
            jsonPath("$.items[0].customerName") { doesNotExist() }
            jsonPath("$.items[0].reviewerName") { doesNotExist() }
            jsonPath("$.items[0].profilePhotoUrl") { doesNotExist() }
        }
        val otherProvider = rawAccount(AccountRole.SERVICE_PROVIDER)
        mockMvc.get(providerReviewsPath) { bearer(otherProvider) }.andExpect {
            status { isOk() }
            jsonPath("$.items[0].reviewer") { doesNotExist() }
            jsonPath("$.items[0].customerId") { doesNotExist() }
            jsonPath("$.items[0].customerName") { doesNotExist() }
            jsonPath("$.items[0].reviewerName") { doesNotExist() }
            jsonPath("$.items[0].profilePhotoUrl") { doesNotExist() }
        }
        mockMvc.get(customerPhoto) { bearer(otherProvider) }.andExpect { status { isNotFound() } }
        listOf(f.customer, f.provider, stranger).forEach { participant ->
            val response = mockMvc.get(providerReviewsPath) { bearer(participant) }.andExpect {
                status { isOk() }
                header { string("Cache-Control", "no-store") }

                jsonPath("$.items[0].customerId") { value(f.customer.toString()) }
                jsonPath("$.items[0].reviewer.displayName") { value("Test Customer") }
                jsonPath("$.items[0].customerName") { value("Test Customer") }
                jsonPath("$.items[0].reviewerName") { value("Test Customer") }
                val photoUrl = JsonPath.read<String>(customerReview, "$.items[0].reviewer.profilePhotoUrl")
                jsonPath("$.items[0].reviewer.profilePhotoUrl") { value(photoUrl) }
                jsonPath("$.items[0].profilePhotoUrl") { value(photoUrl) }
                jsonPath("$.items[0].bookingId") { doesNotExist() }
            }.andReturn().response
            assertContains(response.getHeaders("Vary").flatMap { it.split(',') }.map(String::trim), "Authorization")
        }

        val customerReviewsPath = "/api/v1/customers/${f.customer}/reviews"
        mockMvc.get(customerReviewsPath).andExpect { status { isUnauthorized() } }
        mockMvc.get(customerReviewsPath) { bearer(stranger) }.andExpect {
            status { isForbidden() }
            jsonPath("$.code") { value("CUSTOMER_REVIEWS_ACCESS_DENIED") }
        }
        mockMvc.get(customerReviewsPath) { bearer(otherProvider) }.andExpect { status { isForbidden() } }
        jdbc.update(
            """
            insert into proposals(id, request_id, provider_id, proposed_price, expected_timeline, provider_message, status, created_at, updated_at, rejected_at)
            select ?, request_id, ?, 700, 'One day', 'Prior proposal from this provider', 'REJECTED', now(), now(), now()
            from bookings where id = ?
            """.trimIndent(), UUID.randomUUID(), otherProvider, f.booking,
        )
        mockMvc.get(customerReviewsPath) { bearer(otherProvider); param("size", "1") }.andExpect {
            status { isOk() }
            jsonPath("$.totalItems") { value(1) }
            jsonPath("$.size") { value(1) }
            jsonPath("$.items[0].rating") { value(4) }
            jsonPath("$.items[0].reviewerLabel") { value("Service provider") }
            jsonPath("$.items[0].reviewer") { doesNotExist() }
            jsonPath("$.items[0].providerId") { doesNotExist() }
            jsonPath("$.items[0].providerName") { doesNotExist() }
            jsonPath("$.items[0].reviewerName") { doesNotExist() }
            jsonPath("$.items[0].profilePhotoUrl") { doesNotExist() }
            jsonPath("$.items[0].bookingId") { doesNotExist() }
        }
        val providerPhotoUrl = JsonPath.read<String>(providerReview, "$.items[0].reviewer.profilePhotoUrl")
        listOf(f.customer, f.provider).forEach { participant ->
            mockMvc.get(customerReviewsPath) { bearer(participant) }.andExpect {
                status { isOk() }
                jsonPath("$.items[0].rating") { value(4) }
                jsonPath("$.items[0].comment") { value("አብሮ ለመሥራት ቀላል ነበር።") }
                jsonPath("$.items[0].providerId") { value(f.provider.toString()) }
                jsonPath("$.items[0].providerName") { value("Test Provider") }
                jsonPath("$.items[0].reviewerName") { value("Test Provider") }
                jsonPath("$.items[0].profilePhotoUrl") { value(providerPhotoUrl) }
                jsonPath("$.items[0].reviewer.displayName") { value("Test Provider") }
                jsonPath("$.items[0].reviewer.profilePhotoUrl") { value(providerPhotoUrl) }
            }
        }

        jdbc.update("update accounts set status='SUSPENDED' where id=?", f.provider)
        mockMvc.get(providerReviewsPath) { bearer(stranger) }.andExpect {
            status { isOk() }; jsonPath("$.items[0].reviewer") { doesNotExist() }
        }
        mockMvc.get(customerPhoto) { bearer(stranger) }.andExpect { status { isNotFound() } }
        jdbc.update("update accounts set status='ACTIVE' where id=?", f.provider)

        mockMvc.post("/api/v1/me/blocks") {
            bearer(f.customer); json("""{"blockedAccountId":"${f.provider}"}""")
        }.andExpect { status { isCreated() } }
        mockMvc.get(customerPhoto) { bearer(f.provider) }.andExpect { status { isNotFound() } }
        mockMvc.get(customerPhoto) { bearer(stranger) }.andExpect { status { isNotFound() } }
        mockMvc.get(providerReviewsPath) { bearer(stranger) }.andExpect {
            status { isOk() }; jsonPath("$.items[0].customerId") { doesNotExist() }
        }
        mockMvc.get(providerReviewsPath) { bearer(f.provider) }.andExpect {
            status { isOk() }
            jsonPath("$.items[0].reviewer") { doesNotExist() }
            jsonPath("$.items[0].customerId") { doesNotExist() }
            jsonPath("$.items[0].customerName") { doesNotExist() }
            jsonPath("$.items[0].reviewerName") { doesNotExist() }
            jsonPath("$.items[0].profilePhotoUrl") { doesNotExist() }
        }
        mockMvc.get(customerReviewsPath) { bearer(f.provider) }.andExpect {
            status { isConflict() }; jsonPath("$.code") { value("INTERACTION_BLOCKED") }
        }
        mockMvc.get("/api/v1/me/reviews") { bearer(f.provider) }.andExpect {
            status { isOk() }
            jsonPath("$.totalItems") { value(1) }
            jsonPath("$.items[0].reviewer") { doesNotExist() }
        }
        mockMvc.get(customerReviewsPath) { bearer(f.customer) }.andExpect {
            status { isOk() }
            jsonPath("$.items[0].providerId") { doesNotExist() }
            jsonPath("$.items[0].profilePhotoUrl") { doesNotExist() }
        }

        val providerReviewId = JsonPath.read<String>(providerReview, "$.items[0].id")
        mockMvc.post("/api/v1/admin/feedback/$providerReviewId/moderation") {
            bearer(f.admin); json("""{"visible":false,"reason":"Reported review hidden"}""")
        }.andExpect { status { isOk() } }
        mockMvc.get("/api/v1/me/reviews") { bearer(f.customer) }.andExpect {
            status { isOk() }; jsonPath("$.totalItems") { value(0) }
        }
        mockMvc.get(customerReviewsPath) { bearer(otherProvider) }.andExpect {
            status { isOk() }; jsonPath("$.totalItems") { value(0) }
        }
        val hiddenPhoto = JsonPath.read<String>(providerReview, "$.items[0].reviewer.profilePhotoUrl")
        mockMvc.get(hiddenPhoto) { bearer(f.provider) }.andExpect { status { isNotFound() } }
    }

    private fun receivedReview(viewer: UUID, name: String, role: String): String {
        return mockMvc.get("/api/v1/me/reviews") { bearer(viewer) }.andExpect {
            status { isOk() }
            jsonPath("$.totalItems") { value(1) }
            jsonPath("$.items[0].reviewer.displayName") { value(name) }
            jsonPath("$.items[0].reviewer.role") { value(role) }
            jsonPath("$.items[0].reviewer.profilePhotoUrl") { exists() }
            jsonPath("$.items[0].reviewer.accountId") { doesNotExist() }
            jsonPath("$.items[0].reviewer.email") { doesNotExist() }
            jsonPath("$.items[0].reviewer.phone") { doesNotExist() }
        }.andReturn().response.contentAsString

    }

    @Test
    fun `admin dashboard audit filters and account status operations are authorized and data backed`() {
        val admin = rawAccount(AccountRole.ADMIN)
        val customer = rawAccount(AccountRole.CUSTOMER)
        val target = rawAccount(AccountRole.SERVICE_PROVIDER)
        mockMvc.get("/api/v1/admin/dashboard") { bearer(customer) }.andExpect { status { isForbidden() } }
        mockMvc.post("/api/v1/admin/accounts/$target/status") {
            bearer(customer); json("""{"status":"SUSPENDED"}""")
        }.andExpect { status { isForbidden() } }
        mockMvc.post("/api/v1/admin/accounts/$target/status") {
            bearer(admin); json("""{"status":"SUSPENDED"}""")
        }.andExpect { status { isOk() }; jsonPath("$.status") { value("SUSPENDED") }; jsonPath("$.roles[0]") { value("SERVICE_PROVIDER") } }
        assertEquals("SUSPENDED", jdbc.queryForObject("select status from accounts where id=?", String::class.java, target))

        val expectedCustomers = jdbc.queryForObject("select count(*) from account_roles r join accounts a on a.id=r.account_id where r.role='CUSTOMER' and a.status='ACTIVE' and not a.history_only", Long::class.java)!!
        val expectedProviders = jdbc.queryForObject("select count(*) from account_roles r join accounts a on a.id=r.account_id where r.role='SERVICE_PROVIDER' and a.status='ACTIVE' and not a.history_only", Long::class.java)!!
        mockMvc.get("/api/v1/admin/dashboard") { bearer(admin) }.andExpect {
            status { isOk() }; jsonPath("$.totalCustomers") { value(expectedCustomers) }; jsonPath("$.totalProviders") { value(expectedProviders) }
            jsonPath("$.verificationCounts") { exists() }; jsonPath("$.bookingCounts") { exists() }; jsonPath("$.postingFeeCounts") { exists() }
        }
        mockMvc.get("/api/v1/admin/audit-events?actorId=$admin&eventType=ACCOUNT_STATUS_CHANGED&page=0&size=10") { bearer(admin) }
            .andExpect {
                status { isOk() }; jsonPath("$.totalItems") { value(1) }; jsonPath("$.items[0].subjectId") { value(target.toString()) }
                jsonPath("$.items[0].messageBody") { doesNotExist() }; jsonPath("$.items[0].paymentPayload") { doesNotExist() }
            }
    }

    @Test
    fun `AI suggestion validates active category output degrades safely and never persists a request`() {
        val customer = rawAccount(AccountRole.CUSTOMER)
        val active = category(true)
        val inactive = category(false)
        val before = jdbc.queryForObject("select count(*) from service_requests", Long::class.java)!!

        fakeAi.response = RawCategorySuggestion(active.toString(), 0.91, "The description matches this active category.")
        mockMvc.post("/api/v1/customers/me/category-suggestions") {
            bearer(customer); json("""{"description":"I need a qualified technician to repair a leaking kitchen pipe."}""")
        }.andExpect {
            status { isOk() }; jsonPath("$.suggestedCategoryId") { value(active.toString()) }; jsonPath("$.advisory") { value(true) }
        }
        assertEquals(before, jdbc.queryForObject("select count(*) from service_requests", Long::class.java))

        fakeAi.response = RawCategorySuggestion(UUID.randomUUID().toString(), 0.5, "Invented")
        suggest(customer).andExpect { status { isBadRequest() }; jsonPath("$.code") { value("AI_SUGGESTION_INVALID") } }
        fakeAi.response = RawCategorySuggestion(inactive.toString(), 0.5, "Inactive")
        suggest(customer).andExpect { status { isBadRequest() }; jsonPath("$.code") { value("AI_SUGGESTION_INVALID") } }
        fakeAi.response = RawCategorySuggestion(null, null, null)
        suggest(customer).andExpect { status { isBadRequest() }; jsonPath("$.code") { value("AI_SUGGESTION_INVALID") } }
        fakeAi.unavailable = true
        suggest(customer).andExpect { status { isServiceUnavailable() }; jsonPath("$.code") { value("AI_SUGGESTION_UNAVAILABLE") } }
    }

    private data class Fixture(val admin: UUID, val customer: UUID, val provider: UUID, val category: UUID, val booking: UUID)

    private fun fixture(completed: Boolean): Fixture {
        val admin = rawAccount(AccountRole.ADMIN)
        val customer = rawAccount(AccountRole.CUSTOMER)
        val provider = rawAccount(AccountRole.SERVICE_PROVIDER)
        approve(customer, "CUSTOMER", admin); approve(provider, "PROVIDER", admin)
        val category = category(true)
        jdbc.update("insert into provider_profiles(account_id,professional_description,experience_years,service_area,pricing_summary,setup_complete,created_at,updated_at) values (?,'Feedback provider',5,'Addis Ababa','Fixed quote',true,now(),now())", provider)
        jdbc.update("insert into provider_profile_skills(provider_id,skill) values (?,'Feedback service')", provider)
        jdbc.update("insert into provider_service_categories(provider_id,category_id,created_at) values (?,?,now())", provider, category)
        val request = UUID.randomUUID(); val proposal = UUID.randomUUID(); val booking = UUID.randomUUID()
        jdbc.update("insert into service_requests(id,customer_id,request_type,status,category_id,provider_id,description,general_area,exact_location,preferred_date,created_at,updated_at) values (?,?,'JOB_POSTING','PROVIDER_SELECTED',?,?,?,'Bole','Private feedback fixture address',current_date,now(),now())",
            request, customer, category, provider, "Completed service feedback fixture")
        jdbc.update("insert into proposals(id,request_id,provider_id,proposed_price,expected_timeline,provider_message,status,created_at,updated_at) values (?,?,?,700.00,'One day','Feedback proposal','ACCEPTED',now(),now())", proposal, request, provider)
        val start = OffsetDateTime.now().minusDays(2); val end = start.plusHours(2)
        if (completed) {
            jdbc.update("insert into bookings(id,request_id,proposal_id,customer_id,provider_id,scheduled_start,scheduled_end,agreed_price,currency,status,confirmed_at,started_at,provider_reported_complete_at,completed_at) values (?,?,?,?,?,?,?,700.00,'ETB','COMPLETED',now()-interval '3 day',now()-interval '2 day',now()-interval '2 day',now()-interval '2 day')",
                booking, request, proposal, customer, provider, start, end)
        } else {
            jdbc.update("insert into bookings(id,request_id,proposal_id,customer_id,provider_id,scheduled_start,scheduled_end,agreed_price,currency,status,confirmed_at) values (?,?,?,?,?,?,?,700.00,'ETB','CONFIRMED',now())",
                booking, request, proposal, customer, provider, start.plusDays(5), end.plusDays(5))
        }
        jdbc.update("insert into booking_status_history(id,booking_id,from_status,to_status,actor_account_id,actor_context,occurred_at) values (?,?,null,?,?, 'CUSTOMER',now())",
            UUID.randomUUID(), booking, if (completed) "COMPLETED" else "CONFIRMED", customer)
        return Fixture(admin, customer, provider, category, booking)
    }

    private fun category(active: Boolean): UUID = UUID.randomUUID().also {
        jdbc.update("insert into service_categories(id,name_en,name_am,active,created_at,updated_at) values (?,?,?, ?,now(),now())", it, "Milestone8-$it", "አገልግሎት", active)
    }
    private fun approve(accountId: UUID, subject: String, adminId: UUID) {
        jdbc.update("insert into marketplace_verifications(id,account_id,subject_role,status,submitted_at,reviewed_at,reviewer_admin_id,decision_note,created_at,updated_at) values (?, ?, ?, 'APPROVED',now(),now(),?,'approved',now(),now())",
            UUID.randomUUID(), accountId, subject, adminId)
    }
    private fun rawAccount(role: AccountRole): UUID = UUID.randomUUID().also {
        jdbc.update("insert into accounts(id,email,password_hash,status,email_verified,phone_verified,credential_version,created_at,updated_at) values (?,?,'hash','ACTIVE',true,false,1,now(),now())", it, "$role-$it@example.test")
        jdbc.update("insert into account_roles(account_id,role) values (?,?)", it, role.name)
    }
    private fun suggest(customer: UUID) = mockMvc.post("/api/v1/customers/me/category-suggestions") {
        bearer(customer); json("""{"description":"I need a technician for a detailed home repair service."}""")
    }
    private fun access(id: UUID) = tokens.issue(accounts.findById(id)!!, UUID.randomUUID(), Instant.now()).value
    private fun org.springframework.test.web.servlet.MockHttpServletRequestDsl.bearer(id: UUID) { header("Authorization", "Bearer ${access(id)}") }
    private fun org.springframework.test.web.servlet.MockHttpServletRequestDsl.json(value: String) { contentType = MediaType.APPLICATION_JSON; content = value }

    class FakeCategorySuggestionPort : CategorySuggestionPort {
        var response = RawCategorySuggestion(null, null, null)
        var unavailable = false
        override fun suggest(description: String, candidates: List<CategorySuggestionCandidate>): RawCategorySuggestion {
            if (unavailable) throw AiSuggestionUnavailableException()
            return response
        }
    }

    @TestConfiguration
    class AiTestConfiguration {
        @Bean @Primary fun categorySuggestionPort() = FakeCategorySuggestionPort()
    }

    companion object {
        @Container @ServiceConnection @JvmStatic val postgres = PostgreSQLContainer("postgres:17-alpine")
    }
}
