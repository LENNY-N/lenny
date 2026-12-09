package com.skilledservices.platform.identity

import com.jayway.jsonpath.JsonPath
import com.skilledservices.platform.identity.domain.*
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.testcontainers.service.connection.ServiceConnection
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc
import org.springframework.http.MediaType
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.test.web.servlet.MockHttpServletRequestDsl
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.get
import org.springframework.test.web.servlet.post
import org.springframework.test.web.servlet.put
import org.testcontainers.junit.jupiter.Container
import org.testcontainers.junit.jupiter.Testcontainers
import org.testcontainers.postgresql.PostgreSQLContainer
import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.util.UUID
import kotlin.test.assertEquals

@SpringBootTest
@AutoConfigureMockMvc
@Testcontainers
class ProviderMarketplaceModePostgresIntegrationTest {
    @Autowired private lateinit var mvc: MockMvc
    @Autowired private lateinit var jdbc: JdbcTemplate
    @Autowired private lateinit var accounts: AccountStore
    @Autowired private lateinit var tokens: AccessTokenPort

    @Test
    fun `a provider switches to customer and books another provider while self interaction stays blocked`() {
        val owner = provider()
        val other = provider()
        val providerToken = access(owner)
        val response = switch(providerToken, "CUSTOMER").andExpect {
            status { isOk() }
            jsonPath("$.user.id") { value(owner.toString()) }
            jsonPath("$.user.roles.length()") { value(1) }
            jsonPath("$.user.roles[0]") { value("CUSTOMER") }
            jsonPath("$.user.marketplaceMode") { value("CUSTOMER") }
            jsonPath("$.user.canSwitchMarketplaceMode") { value(true) }
            jsonPath("$.user.marketplaceVerifications[0].status") { value("APPROVED") }
        }.andReturn().response.contentAsString
        val initialCustomerToken = token(response)
        mvc.get("/api/v1/me") { bearer(providerToken) }.andExpect { status { isUnauthorized() } }
        val refreshed = mvc.post("/api/v1/auth/refresh") {
            json("""{"refreshToken":"${JsonPath.read<String>(response, "$.refreshToken")}"}""")
        }.andExpect {
            status { isOk() }; jsonPath("$.user.roles[0]") { value("CUSTOMER") }
        }.andReturn().response.contentAsString
        val customerToken = token(refreshed)
        mvc.get("/api/v1/customers/me/profile") { bearer(customerToken) }.andExpect {
            status { isOk() }; jsonPath("$.fullName") { value("Mode Test Provider") }
            jsonPath("$.serviceAreaId") { value("bole") }
            jsonPath("$.dateOfBirth") { value("1995-04-12") }
            jsonPath("$.gender") { value("FEMALE") }
        }
        mvc.get("/api/v1/customers/me/onboarding") { bearer(customerToken) }.andExpect {
            status { isOk() }; jsonPath("$.marketplaceEligible") { value(true) }; jsonPath("$.setupComplete") { value(true) }
        }
        mvc.get("/api/v1/providers/me/profile") { bearer(customerToken) }.andExpect { status { isForbidden() } }
        mvc.put("/api/v1/customers/me/profile") {
            bearer(customerToken)
            json("""{"fullName":"Mode Test Provider","phone":"+251911010203","serviceAreaId":"bole","preferredLanguage":"EN"}""")
        }.andExpect {
            status { isForbidden() }; jsonPath("$.code") { value("identity.marketplace_mode_contact_read_only") }
        }

        mvc.get("/api/v1/providers?categoryId=$CATEGORY&sort=recommended&serviceArea=Bole") { bearer(customerToken) }.andExpect {
            status { isOk() }
            jsonPath("$.items[?(@.providerId == '$owner')]") { isEmpty() }
            jsonPath("$.items[?(@.providerId == '$other')].providerId") {
                value(org.hamcrest.Matchers.contains(other.toString()))
            }
        }
        mvc.get("/api/v1/providers/$owner") { bearer(customerToken) }.andExpect { status { isNotFound() } }
        mvc.get("/api/v1/providers/compare?ids=$owner,$other") { bearer(customerToken) }.andExpect { status { isNotFound() } }
        mvc.get("/api/v1/providers/$owner") { bearer(access(other)) }.andExpect { status { isOk() } }
        mvc.get("/api/v1/providers/$owner/reviews") { bearer(customerToken) }.andExpect { status { isForbidden() } }
        invite(customerToken, owner).andExpect {
            status { isForbidden() }; jsonPath("$.code") { value("SELF_INTERACTION_NOT_ALLOWED") }
        }

        val request = invite(customerToken, other).andExpect { status { isOk() } }.id()
        val invitation = jdbc.queryForObject("select id from invitations where request_id=?", UUID::class.java, UUID.fromString(request))
        val otherToken = access(other)
        mvc.post("/api/v1/providers/me/invitations/$invitation/accept") { bearer(otherToken) }.andExpect { status { isOk() } }
        val proposal = mvc.post("/api/v1/providers/me/requests/$request/proposals") {
            bearer(otherToken); json(PROPOSAL)
        }.andExpect { status { isOk() } }.id()
        val start = LocalDate.now(ADDIS).plusDays(5).atTime(11, 0).atZone(ADDIS).toOffsetDateTime()
        val booking = mvc.post("/api/v1/customers/me/proposals/$proposal/accept") {
            bearer(customerToken); json("""{"scheduledStart":"$start"}""")
        }.andExpect {
            status { isOk() }; jsonPath("$.providerId") { value(other.toString()) }
        }.id()
        mvc.post("/api/v1/providers/me/bookings/$booking/start") { bearer(otherToken) }.andExpect { status { isOk() } }
        mvc.post("/api/v1/providers/me/bookings/$booking/report-complete") { bearer(otherToken) }.andExpect { status { isOk() } }
        mvc.post("/api/v1/customers/me/bookings/$booking/confirm-completion") { bearer(customerToken) }.andExpect { status { isOk() } }
        mvc.post("/api/v1/customers/me/bookings/$booking/provider-feedback") {
            bearer(customerToken); json("""{"rating":5,"comment":"Great work"}""")
        }.andExpect { status { isCreated() } }
        mvc.post("/api/v1/providers/me/bookings/$booking/customer-feedback") {
            bearer(otherToken); json("""{"rating":5}""")
        }.andExpect { status { isCreated() } }

        val newProviderToken = token(switch(customerToken, "SERVICE_PROVIDER").andExpect {
            status { isOk() }; jsonPath("$.user.roles[0]") { value("SERVICE_PROVIDER") }
        }.andReturn().response.contentAsString)
        mvc.get("/api/v1/me") { bearer(initialCustomerToken) }.andExpect { status { isUnauthorized() } }
        mvc.post("/api/v1/auth/refresh") {
            json("""{"refreshToken":"${JsonPath.read<String>(refreshed, "$.refreshToken")}"}""")
        }.andExpect { status { isUnauthorized() } }
        mvc.get("/api/v1/providers/me/profile") { bearer(newProviderToken) }.andExpect {
            status { isOk() }; jsonPath("$.fullName") { value("Mode Test Provider") }
        }
        mvc.get("/api/v1/customers/me/bookings") { bearer(newProviderToken) }.andExpect { status { isForbidden() } }
        mvc.get("/api/v1/customers/$owner/reviews") { bearer(newProviderToken) }.andExpect { status { isForbidden() } }
        mvc.get("/api/v1/customers/$owner/reviews") { bearer(otherToken) }.andExpect {
            status { isOk() }; jsonPath("$.totalItems") { value(1) }
        }
        mvc.post("/api/v1/providers/me/bookings/$booking/customer-feedback") {
            bearer(newProviderToken); json("""{"rating":5,"comment":"Self review"}""")
        }.andExpect { status { isForbidden() } }

        val again = token(switch(newProviderToken, "CUSTOMER").andExpect { status { isOk() } }.andReturn().response.contentAsString)
        mvc.get("/api/v1/customers/me/bookings") { bearer(again) }.andExpect {
            status { isOk() }; jsonPath("$.items[0].id") { value(booking) }
        }
        assertEquals(1, jdbc.queryForObject("select count(*) from customer_profiles where account_id=?", Int::class.java, owner))
    }

    @Test
    fun `native customers cannot switch and unapproved providers remain ineligible`() {
        val customer = account(AccountRole.CUSTOMER)
        switch(access(customer), "SERVICE_PROVIDER").andExpect {
            status { isForbidden() }; jsonPath("$.code") { value("identity.marketplace_mode_forbidden") }
        }
        switch(access(customer), "CUSTOMER").andExpect { status { isForbidden() } }
        val provider = provider(area = "All Addis Ababa", approved = false)
        switch(access(provider), "ADMIN").andExpect { status { isBadRequest() } }
        val customerToken = token(switch(access(provider), "CUSTOMER").andExpect { status { isOk() } }.andReturn().response.contentAsString)
        mvc.get("/api/v1/customers/me/profile") { bearer(customerToken) }.andExpect {
            status { isOk() }; jsonPath("$.fullName") { value("Mode Test Provider") }
        }
        mvc.get("/api/v1/customers/me/onboarding") { bearer(customerToken) }.andExpect {
            status { isOk() }
            jsonPath("$.requirements.serviceAreaSelected") { value(false) }
            jsonPath("$.verificationStatus") { value("PENDING") }
            jsonPath("$.marketplaceEligible") { value(false) }
        }
    }

    @Test
    fun `citywide providers inherit setup without inventing a customer district including existing switched profiles`() {
        val owner = provider(area = "All Addis Ababa")
        val customerToken = token(switch(access(owner), "CUSTOMER").andExpect {
            status { isOk() }
        }.andReturn().response.contentAsString)
        mvc.get("/api/v1/customers/me/profile") { bearer(customerToken) }.andExpect {
            status { isOk() }
            jsonPath("$.fullName") { value("Mode Test Provider") }
            jsonPath("$.dateOfBirth") { value("1995-04-12") }
            jsonPath("$.gender") { value("FEMALE") }
            jsonPath("$.serviceAreaId") { value("") }
            jsonPath("$.setupComplete") { value(true) }
        }
        // Reproduce a customer mirror created before this correction. Readiness
        // must be computed correctly without a migration or an extra mode switch.
        jdbc.update("update customer_profiles set setup_complete=false where account_id=?", owner)
        mvc.get("/api/v1/customers/me/onboarding") { bearer(customerToken) }.andExpect {
            status { isOk() }
            jsonPath("$.requirements.serviceAreaSelected") { value(false) }
            jsonPath("$.profileSetupInherited") { value(true) }
            jsonPath("$.setupComplete") { value(true) }
            jsonPath("$.setupStatus") { value("COMPLETE") }
            jsonPath("$.verificationStatus") { value("APPROVED") }
            jsonPath("$.marketplaceEligible") { value(true) }
        }
        mvc.get("/api/v1/customers/me/profile") { bearer(customerToken) }.andExpect {
            status { isOk() }; jsonPath("$.setupComplete") { value(true) }
        }
        mvc.post("/api/v1/customers/me/requests") {
            bearer(customerToken)
            json("""{"type":"JOB_POSTING","categoryId":"$CATEGORY","title":"Inspect wiring","description":"Please inspect the wiring in the hallway.","generalArea":"Bole","exactLocation":"Test address","preferredDate":"${LocalDate.now(ADDIS).plusDays(6)}"}""")
        }.andExpect { status { isOk() } }

        val providerToken = token(switch(customerToken, "SERVICE_PROVIDER").andExpect {
            status { isOk() }
        }.andReturn().response.contentAsString)
        mvc.get("/api/v1/providers/me/profile") { bearer(providerToken) }.andExpect {
            status { isOk() }; jsonPath("$.serviceArea") { value("All Addis Ababa") }
        }
        val again = token(switch(providerToken, "CUSTOMER").andExpect { status { isOk() } }
            .andReturn().response.contentAsString)
        mvc.get("/api/v1/customers/me/onboarding") { bearer(again) }.andExpect {
            status { isOk() }; jsonPath("$.setupComplete") { value(true) }
        }
        assertEquals(1, jdbc.queryForObject("select count(*) from customer_profiles where account_id=?", Int::class.java, owner))
    }

    @Test
    fun `setup inheritance never completes missing provider demographics or native customer setup`() {
        val owner = provider(area = "Bole, Yeka")
        jdbc.update("update accounts set date_of_birth=null,gender=null where id=?", owner)
        val customerToken = token(switch(access(owner), "CUSTOMER").andExpect { status { isOk() } }
            .andReturn().response.contentAsString)
        mvc.get("/api/v1/customers/me/onboarding") { bearer(customerToken) }.andExpect {
            status { isOk() }
            jsonPath("$.profileSetupInherited") { value(false) }
            jsonPath("$.setupComplete") { value(false) }
        }
        val native = account(AccountRole.CUSTOMER)
        jdbc.update("insert into customer_profiles(account_id,full_name,service_area_id,service_area,preferred_language,setup_complete,created_at,updated_at) values (?,'Customer','','','EN',false,now(),now())", native)
        jdbc.update("insert into marketplace_verifications(id,account_id,subject_role,status,created_at,updated_at) values (?,?,'CUSTOMER','PENDING',now(),now())", UUID.randomUUID(), native)
        mvc.get("/api/v1/customers/me/onboarding") { bearer(access(native)) }.andExpect {
            status { isOk() }
            jsonPath("$.requirements.serviceAreaSelected") { value(false) }
            jsonPath("$.profileSetupInherited") { value(false) }
            jsonPath("$.setupComplete") { value(false) }
        }
    }

    @Test
    fun `a dual account cannot discover or submit a proposal to its own job in provider mode`() {
        val owner = provider()
        val customerToken = token(switch(access(owner), "CUSTOMER").andExpect { status { isOk() } }.andReturn().response.contentAsString)
        val request = mvc.post("/api/v1/customers/me/requests") {
            bearer(customerToken)
            json("""{"type":"JOB_POSTING","categoryId":"$CATEGORY","title":"Inspect wiring","description":"Please inspect the wiring in the hallway.","generalArea":"Bole","exactLocation":"Test address","preferredDate":"${LocalDate.now(ADDIS).plusDays(6)}"}""")
        }.andExpect { status { isOk() } }.id()
        jdbc.update("update service_requests set status='OPEN' where id=?", UUID.fromString(request))
        val providerToken = token(switch(customerToken, "SERVICE_PROVIDER").andExpect { status { isOk() } }.andReturn().response.contentAsString)
        mvc.get("/api/v1/providers/me/jobs") { bearer(providerToken) }.andExpect {
            status { isOk() }; jsonPath("$.items[?(@.requestId == '$request')]") { isEmpty() }
        }
        mvc.get("/api/v1/providers/me/jobs/$request/customer") { bearer(providerToken) }.andExpect { status { isForbidden() } }
        mvc.post("/api/v1/providers/me/requests/$request/proposals") {
            bearer(providerToken); json(PROPOSAL)
        }.andExpect {
            status { isForbidden() }; jsonPath("$.code") { value("SELF_INTERACTION_NOT_ALLOWED") }
        }
    }

    private fun switch(token: String, mode: String) = mvc.post("/api/v1/me/marketplace-mode") {
        bearer(token); json("""{"mode":"$mode"}""")
    }

    private fun invite(token: String, provider: UUID) = mvc.post("/api/v1/customers/me/requests") {
        bearer(token)
        json("""{"type":"DIRECT_INVITATION","categoryId":"$CATEGORY","providerId":"$provider","title":"Repair wiring","description":"Please repair some wiring in the hallway.","generalArea":"Bole","exactLocation":"Test address","preferredDate":"${LocalDate.now(ADDIS).plusDays(5)}"}""")
    }

    private fun provider(area: String = "Bole", approved: Boolean = true): UUID {
        val id = account(AccountRole.SERVICE_PROVIDER)
        val admin = account(AccountRole.ADMIN)
        jdbc.update("""
            insert into marketplace_verifications(id,account_id,subject_role,status,submitted_at,reviewed_at,reviewer_admin_id,decision_note,created_at,updated_at)
            values (?,?,'PROVIDER',?,now(),now(),?,'approved',now(),now())
            """.trimIndent(), UUID.randomUUID(), id, if (approved) "APPROVED" else "REJECTED", admin)
        jdbc.update("""
            insert into provider_profiles(account_id,full_name,professional_description,experience_years,service_area,pricing_summary,setup_complete,created_at,updated_at)
            values (?,'Mode Test Provider','Experienced household service provider',6,?,'Call for a quote',true,now(),now())
            """.trimIndent(), id, area)
        jdbc.update("insert into provider_profile_skills(provider_id,skill) values (?,'Repairs')", id)
        jdbc.update("insert into provider_service_categories(provider_id,category_id,created_at) values (?,?,now())", id, CATEGORY)
        jdbc.update("insert into provider_availability(provider_id,available,updated_at) values (?,true,now())", id)
        DayOfWeek.entries.forEach {
            jdbc.update("insert into provider_availability_ranges(id,provider_id,day_of_week,start_time,end_time) values (?,?,?,'08:00','17:00')",
                UUID.randomUUID(), id, it.name)
        }
        return id
    }

    private fun account(role: AccountRole): UUID {
        val id = UUID.randomUUID()
        jdbc.update("insert into accounts(id,email,password_hash,status,email_verified,phone_verified,credential_version,created_at,updated_at,date_of_birth,gender) values (?,?,'fixture-hash','ACTIVE',true,false,1,now(),now(),date '1995-04-12','FEMALE')",
            id, "$id@example.test")
        jdbc.update("insert into account_roles(account_id,role) values (?,?)", id, role.name)
        return id
    }

    private fun access(id: UUID) = tokens.issue(accounts.findById(id)!!, UUID.randomUUID(), Instant.now()).value
    private fun token(response: String): String = JsonPath.read(response, "$.accessToken")
    private fun org.springframework.test.web.servlet.ResultActionsDsl.id(): String =
        JsonPath.read(andReturn().response.contentAsString, "$.id")
    private fun MockHttpServletRequestDsl.bearer(token: String) { header("Authorization", "Bearer $token") }
    private fun MockHttpServletRequestDsl.json(body: String) { contentType = MediaType.APPLICATION_JSON; content = body }

    companion object {
        private val ADDIS = ZoneId.of("Africa/Addis_Ababa")
        private val CATEGORY = UUID.fromString("10000000-0000-4000-8000-000000000001")
        private const val PROPOSAL = """{"proposedPrice":950,"expectedTimeline":"One hour","providerMessage":"I can repair the hallway wiring."}"""
        @Container @ServiceConnection @JvmStatic val postgres = PostgreSQLContainer("postgres:17-alpine")
    }
}
