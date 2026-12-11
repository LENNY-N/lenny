package com.skilledservices.platform.administration

import com.skilledservices.platform.identity.application.AccountAdministrationService
import com.skilledservices.platform.identity.domain.*
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.testcontainers.service.connection.ServiceConnection
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc
import org.springframework.http.MediaType
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.security.access.AccessDeniedException
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.get
import org.springframework.test.web.servlet.post
import org.springframework.test.web.servlet.put
import org.testcontainers.junit.jupiter.Container
import org.testcontainers.junit.jupiter.Testcontainers
import org.testcontainers.postgresql.PostgreSQLContainer
import tools.jackson.databind.ObjectMapper
import java.time.Instant
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

@SpringBootTest
@AutoConfigureMockMvc
@Testcontainers
class AdminAccessPostgresIntegrationTest {
    @Autowired lateinit var mvc: MockMvc
    @Autowired lateinit var jdbc: JdbcTemplate
    @Autowired lateinit var accounts: AccountStore
    @Autowired lateinit var tokens: AccessTokenPort
    @Autowired lateinit var passwords: PasswordHashPort
    @Autowired lateinit var administration: AccountAdministrationService
    @Autowired lateinit var mapper: ObjectMapper

    @BeforeEach
    fun isolateActiveAdministrators() {
        // This class owns a disposable PostgreSQL container. Old fixtures must not mask last-admin checks.
        jdbc.update("update accounts set status='SUSPENDED' where not history_only")
    }

    @Test
    fun `real login handover promotes an existing customer and demotes the original admin to customer`() {
        val original = account(AccountRole.ADMIN)
        val successor = account(AccountRole.CUSTOMER)
        val originalLogin = login(original)
        val successorLogin = login(successor)
        change(originalLogin.access, successor, true).andExpect {
            status { isOk() }
            header { string("Cache-Control", "no-store") }
            jsonPath("$.id") { value(successor.toString()) }
            jsonPath("$.adminAccess") { value(true) }
            jsonPath("$.reauthenticationRequired") { value(true) }
            jsonPath("$.roles") { value(org.hamcrest.Matchers.containsInAnyOrder("ADMIN", "CUSTOMER")) }
        }
        invalidated(successorLogin)
        val promotedLogin = login(successor)
        mvc.get("/api/v1/admin/accounts/$original") { bearer(promotedLogin.access) }.andExpect { status { isOk() } }
        change(promotedLogin.access, original, false).andExpect {
            status { isOk() }; jsonPath("$.adminAccess") { value(false) }
            jsonPath("$.roles[0]") { value("CUSTOMER") }; jsonPath("$.roles.length()") { value(1) }
        }
        invalidated(originalLogin)
        val demotedLogin = login(original)
        mvc.get("/api/v1/me") { bearer(demotedLogin.access) }.andExpect {
            status { isOk() }; jsonPath("$.roles[0]") { value("CUSTOMER") }
        }
        change(demotedLogin.access, successor, false).andExpect { status { isForbidden() } }

        // The successor has exactly the same power to grant access to another existing account.
        val third = account(AccountRole.CUSTOMER)
        change(promotedLogin.access, third, true).andExpect { status { isOk() } }
        assertEquals(2, accounts.findById(successor)!!.credentialVersion)
        assertEquals(2, accounts.findById(original)!!.credentialVersion)
        assertAudit(original, successor, "ADMIN_ACCESS_GRANTED")
        assertAudit(successor, original, "ADMIN_ACCESS_REVOKED")
        assertAudit(successor, third, "ADMIN_ACCESS_GRANTED")
    }

    @Test
    fun `provider profiles customer mode and demographic data survive promotion and demotion`() {
        val admin = account(AccountRole.ADMIN)
        val provider = account(AccountRole.SERVICE_PROVIDER)
        jdbc.update("update accounts set marketplace_mode='CUSTOMER',date_of_birth='1995-04-12',gender='FEMALE' where id=?", provider)
        jdbc.update("insert into account_roles(account_id,role) values (?,'CUSTOMER')", provider)
        jdbc.update("""insert into provider_profiles(account_id,full_name,professional_description,experience_years,
            service_area,pricing_summary,setup_complete,created_at,updated_at)
            values (?,'Preserved provider','Experienced service provider',6,'Bole','ETB 500',true,now(),now())""", provider)
        jdbc.update("""insert into customer_profiles(account_id,full_name,service_area_id,service_area,preferred_language,
            setup_complete,created_at,updated_at) values (?,'Preserved name','bole','Bole','EN',true,now(),now())""", provider)
        val old = accounts.findById(provider)!!
        val adminToken = access(admin)
        change(adminToken, provider, true).andExpect {
            status { isOk() }; jsonPath("$.marketplaceMode") { doesNotExist() }
        }
        val promoted = accounts.findById(provider)!!
        assertEquals(null, promoted.marketplaceMode)
        assertTrue(AccountRole.ADMIN in promoted.activeRoles)
        change(adminToken, provider, false).andExpect { status { isOk() } }
        val demoted = accounts.findById(provider)!!
        assertEquals(old.roles, demoted.roles)
        assertEquals(old.email, demoted.email)
        assertEquals(old.passwordHash, demoted.passwordHash)
        assertEquals(old.dateOfBirth, demoted.dateOfBirth)
        assertEquals(old.gender, demoted.gender)
        assertEquals("Preserved name", jdbc.queryForObject("select full_name from customer_profiles where account_id=?", String::class.java, provider))
        assertEquals("ETB 500", jdbc.queryForObject("select pricing_summary from provider_profiles where account_id=?", String::class.java, provider))
        // Provider mode can still be selected afterwards using the existing switch endpoint.
        assertTrue(demoted.canSwitchMarketplaceMode)
    }

    @Test
    fun `unauthenticated customers and providers cannot grant administrator access`() {
        val target = account(AccountRole.CUSTOMER)
        mvc.put(path(target)) { contentType = MediaType.APPLICATION_JSON; content = """{"enabled":true}""" }
            .andExpect { status { isUnauthorized() } }
        for (role in listOf(AccountRole.CUSTOMER, AccountRole.SERVICE_PROVIDER)) {
            change(access(account(role)), target, true).andExpect { status { isForbidden() } }
        }
        assertEquals(setOf(AccountRole.CUSTOMER), accounts.findById(target)!!.roles)
    }

    @Test
    fun `self demotion and self suspension cannot remove the last administrator`() {
        val admin = account(AccountRole.ADMIN)
        val token = access(admin)
        change(token, admin, false).andExpect {
            status { isConflict() }; jsonPath("$.code") { value("identity.admin_access_change_invalid") }
        }
        mvc.post("/api/v1/admin/accounts/$admin/status") {
            bearer(token); contentType = MediaType.APPLICATION_JSON; content = """{"status":"SUSPENDED"}"""
        }.andExpect { status { isBadRequest() } }
        assertEquals(1L, activeAdmins())
        // Self-demotion remains prohibited even after a second admin is available.
        account(AccountRole.ADMIN)
        change(token, admin, false).andExpect { status { isConflict() } }
    }

    @Test
    fun `inactive unverified missing and deleted accounts cannot be promoted`() {
        val admin = access(account(AccountRole.ADMIN))
        for (state in listOf("SUSPENDED", "DEACTIVATED")) {
            val target = account(AccountRole.CUSTOMER, status = state)
            change(admin, target, true).andExpect { status { isConflict() } }
            assertEquals(setOf(AccountRole.CUSTOMER), accounts.findById(target)!!.roles)
        }
        val unverified = account(AccountRole.CUSTOMER, verified = false)
        change(admin, unverified, true).andExpect { status { isConflict() } }
        change(admin, UUID.randomUUID(), true).andExpect { status { isNotFound() } }
        val deleted = account(AccountRole.CUSTOMER, status = "DEACTIVATED")
        jdbc.update("update accounts set email=null,password_hash=null,email_verified=false,history_only=true where id=?", deleted)
        change(admin, deleted, true).andExpect { status { isNotFound() } }
        // A phone-only verified account is also eligible; no email address is required.
        val phoneOnly = account(AccountRole.CUSTOMER, verified = false)
        jdbc.update("update accounts set email=null,phone=?,phone_verified=true where id=?", "+2519" + phoneOnly.toString().filter { it.isDigit() }.take(8).padEnd(8, '0'), phoneOnly)
        change(admin, phoneOnly, true).andExpect { status { isOk() } }
    }

    @Test
    fun `retries are idempotent and missing enabled does not accidentally demote an administrator`() {
        val actor = access(account(AccountRole.ADMIN))
        val target = account(AccountRole.CUSTOMER)
        change(actor, target, true).andExpect { status { isOk() } }
        val session = login(target)
        val before = accounts.findById(target)!!
        change(actor, target, true).andExpect {
            status { isOk() }; jsonPath("$.reauthenticationRequired") { value(false) }
        }
        assertEquals(before, accounts.findById(target))
        mvc.get("/api/v1/admin/accounts/$target") { bearer(session.access) }.andExpect { status { isOk() } }
        for (body in listOf("{}", """{"enabled":null}""", """{"enabled":"unexpected"}""")) {
            mvc.put(path(target)) { bearer(actor); contentType = MediaType.APPLICATION_JSON; content = body }
                .andExpect { status { isBadRequest() } }
        }
        change(actor, target, false).andExpect { status { isOk() } }
        val after = accounts.findById(target)!!
        change(actor, target, false).andExpect {
            status { isOk() }; jsonPath("$.reauthenticationRequired") { value(false) }
        }
        assertEquals(after, accounts.findById(target))
        assertEquals(2L, jdbc.queryForObject("select count(*) from platform_audit_events where subject_id=? and event_type like 'ADMIN_ACCESS_%'", Long::class.java, target))
    }

    @ParameterizedTest
    @ValueSource(strings = ["demote-demote", "suspend-demote", "suspend-suspend"])
    fun `concurrent administrators cannot remove each other's access and leave no active admin`(operations: String) {
        val first = account(AccountRole.ADMIN)
        val second = account(AccountRole.ADMIN)
        val barrier = CountDownLatch(2)
        val pool = Executors.newFixedThreadPool(2)
        try {
            val results = listOf(first to second, second to first).mapIndexed { index, (actor, target) ->
                pool.submit<Result<Unit>> {
                    barrier.countDown()
                    check(barrier.await(10, TimeUnit.SECONDS))
                    runCatching {
                        if (operations.split('-')[index] == "suspend") administration.changeStatus(actor, target, AccountStatus.SUSPENDED)
                        else administration.changeAdminAccess(actor, target, false)
                        Unit
                    }
                }
            }.map { it.get(20, TimeUnit.SECONDS) }
            assertEquals(1, results.count { it.isSuccess })
            assertIs<AccessDeniedException>(results.single { it.isFailure }.exceptionOrNull())
            assertEquals(1L, activeAdmins())
        } finally {
            pool.shutdownNow()
        }
    }

    private fun account(role: AccountRole, status: String = "ACTIVE", verified: Boolean = true): UUID {
        val id = UUID.randomUUID()
        jdbc.update("""insert into accounts(id,email,password_hash,status,email_verified,phone_verified,credential_version,created_at,updated_at)
            values (?,?,?,?,?,false,1,now(),now())""", id, "$id@admin-access.example.test", passwords.hash(PASSWORD), status, verified)
        jdbc.update("insert into account_roles(account_id,role) values (?,?)", id, role.name)
        return id
    }
    private fun access(id: UUID) = tokens.issue(accounts.findById(id)!!, UUID.randomUUID(), Instant.now()).value
    private fun path(id: UUID) = "/api/v1/admin/accounts/$id/admin-access"
    private fun change(token: String, target: UUID, enabled: Boolean) = mvc.put(path(target)) {
        bearer(token); contentType = MediaType.APPLICATION_JSON; content = """{"enabled":$enabled}"""
    }
    private fun org.springframework.test.web.servlet.MockHttpServletRequestDsl.bearer(token: String) = header("Authorization", "Bearer $token")
    private data class Login(val access: String, val refresh: String)
    private fun login(id: UUID): Login {
        val result = mvc.post("/api/v1/auth/login") {
            contentType = MediaType.APPLICATION_JSON
            content = """{"email":"$id@admin-access.example.test","password":"$PASSWORD"}"""
        }.andExpect { status { isOk() } }.andReturn().response.contentAsString
        val json = mapper.readTree(result)
        return Login(json["accessToken"].asString(), json["refreshToken"].asString())
    }
    private fun invalidated(login: Login) {
        mvc.get("/api/v1/me") { bearer(login.access) }.andExpect { status { isUnauthorized() } }
        mvc.post("/api/v1/auth/refresh") {
            contentType = MediaType.APPLICATION_JSON; content = """{"refreshToken":"${login.refresh}"}"""
        }.andExpect { status { isUnauthorized() } }
    }
    private fun activeAdmins() = jdbc.queryForObject("""select count(*) from accounts a where status='ACTIVE'
        and not history_only and exists(select 1 from account_roles r where r.account_id=a.id and role='ADMIN')""", Long::class.java)!!
    private fun assertAudit(actor: UUID, target: UUID, event: String) {
        assertEquals(1L, jdbc.queryForObject("select count(*) from platform_audit_events where actor_account_id=? and subject_id=? and event_type=?", Long::class.java, actor, target, event))
        assertNotNull(accounts.findById(target))
    }

    companion object {
        private const val PASSWORD = "Admin-handover-test-42!"
        @Container @ServiceConnection @JvmStatic val postgres = PostgreSQLContainer("postgres:17-alpine")
    }
}
