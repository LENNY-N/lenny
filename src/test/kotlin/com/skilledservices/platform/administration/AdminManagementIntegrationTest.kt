package com.skilledservices.platform.administration

import com.skilledservices.platform.identity.domain.AccessTokenPort
import com.skilledservices.platform.identity.domain.AccountStore
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.testcontainers.service.connection.ServiceConnection
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc
import org.springframework.http.MediaType
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.delete
import org.springframework.test.web.servlet.get
import org.springframework.test.web.servlet.post
import org.testcontainers.junit.jupiter.Container
import org.testcontainers.junit.jupiter.Testcontainers
import org.testcontainers.postgresql.PostgreSQLContainer
import tools.jackson.databind.ObjectMapper
import java.time.Instant
import java.util.UUID
import kotlin.test.assertEquals
import kotlin.test.assertTrue

@SpringBootTest
@AutoConfigureMockMvc
@Testcontainers
class AdminManagementIntegrationTest {
    @Autowired lateinit var mvc: MockMvc
    @Autowired lateinit var jdbc: JdbcTemplate
    @Autowired lateinit var accounts: AccountStore
    @Autowired lateinit var tokens: AccessTokenPort
    @Autowired lateinit var mapper: ObjectMapper

    private fun account(role: String = "CUSTOMER", status: String = "ACTIVE"): UUID {
        val id = UUID.randomUUID()
        jdbc.update("""insert into accounts(id,email,password_hash,status,email_verified,phone_verified,credential_version,created_at,updated_at)
            values (?,?,'test-hash',?,true,false,1,now(),now())""", id, "$id@example.test", status)
        jdbc.update("insert into account_roles(account_id,role) values (?,?)", id, role)
        return id
    }
    private fun token(id: UUID) = tokens.issue(accounts.findById(id)!!, UUID.randomUUID(), Instant.now()).value
    private fun count(table: String, column: String, id: UUID) =
        jdbc.queryForObject("select count(*) from $table where $column=?", Long::class.java, id)!!

    @Test
    fun `category creation keeps children under the parent and rejects a third level`() {
        val admin = token(account("ADMIN"))
        val result = mvc.post("/api/v1/admin/categories") {
            header("Authorization", "Bearer $admin")
            contentType = MediaType.APPLICATION_JSON
            content = """{"nameEn":"Category ${UUID.randomUUID()}","nameAm":"አዲስ ምድብ","subcategories":[
                {"nameEn":"Child one","nameAm":"ንዑስ አንድ"},{"nameEn":"Child two","nameAm":"ንዑስ ሁለት"}]}"""
        }.andExpect { status { isOk() } }.andReturn().response
        val parent = UUID.fromString(mapper.readTree(result.contentAsString).get("id").asText())
        assertEquals(2L, count("service_categories", "parent_id", parent))
        mvc.get("/api/v1/categories/$parent").andExpect {
            status { isOk() }
            jsonPath("$.subcategories.length()") { value(2) }
            jsonPath("$.subcategories[0].parentId") { value(parent.toString()) }
        }
        val catalog = mvc.get("/api/v1/admin/categories") { header("Authorization", "Bearer $admin") }
            .andExpect { status { isOk() } }.andReturn().response
        assertEquals(2, mapper.readTree(catalog.contentAsString).count { it.get("parentId")?.asText() == parent.toString() })
        val child = jdbc.queryForObject("select id from service_categories where parent_id=? order by name_en limit 1", UUID::class.java, parent)!!
        mvc.post("/api/v1/admin/categories") {
            header("Authorization", "Bearer $admin")
            contentType = MediaType.APPLICATION_JSON
            content = """{"parentId":"$child","nameEn":"Third level","nameAm":"ሦስተኛ ደረጃ"}"""
        }.andExpect { status { isBadRequest() } }
    }

    @Test
    fun `invalid or duplicate children roll back the entire category creation`() {
        val admin = token(account("ADMIN"))
        for (children in listOf(
            """[{"nameEn":"Same","nameAm":"አንድ"},{"nameEn":" same ","nameAm":"ሁለት"}]""",
            """[{"nameEn":"Valid child","nameAm":"አንድ"},{"nameEn":"Invalid child","nameAm":""}]"""
        )) {
            val name = "Rollback ${UUID.randomUUID()}"
            mvc.post("/api/v1/admin/categories") {
                header("Authorization", "Bearer $admin")
                contentType = MediaType.APPLICATION_JSON
                content = """{"nameEn":"$name","nameAm":"ምድብ","subcategories":$children}"""
            }.andExpect { status { is4xxClientError() } }
            assertEquals(0L, jdbc.queryForObject("select count(*) from service_categories where name_en=?", Long::class.java, name))
        }
    }

    @Test
    fun `admin deletes active suspended and deactivated accounts and invalidates access`() {
        val admin = account("ADMIN")
        val adminToken = token(admin)
        for ((role, status) in listOf("CUSTOMER" to "ACTIVE", "SERVICE_PROVIDER" to "SUSPENDED", "CUSTOMER" to "DEACTIVATED")) {
            val target = account(role, status)
            val targetToken = token(target)
            jdbc.update("""insert into refresh_sessions(id,account_id,token_hash,credential_version,created_at,expires_at)
                values (?,?,?,1,now(),now()+interval '1 day')""", UUID.randomUUID(), target, UUID.randomUUID().toString().replace("-", "").repeat(2))
            if (role == "CUSTOMER") {
                jdbc.update("""insert into customer_profiles(account_id,full_name,service_area_id,service_area,preferred_language,setup_complete,created_at,updated_at)
                    values (?,'Delete test','bole','Bole','EN',true,now(),now())""", target)
            }
            mvc.delete("/api/v1/admin/accounts/$target") { header("Authorization", "Bearer $adminToken") }
                .andExpect { status { isNoContent() } }
            for ((table, column) in listOf("accounts" to "id", "account_roles" to "account_id",
                "refresh_sessions" to "account_id", "customer_profiles" to "account_id")) {
                assertEquals(0L, count(table, column, target))
            }
            mvc.get("/api/v1/me") { header("Authorization", "Bearer $targetToken") }
                .andExpect { status { isUnauthorized() } }
            mvc.get("/api/v1/admin/accounts/$target") { header("Authorization", "Bearer $adminToken") }
                .andExpect { status { isNotFound() } }
            mvc.delete("/api/v1/admin/accounts/$target") { header("Authorization", "Bearer $adminToken") }
                .andExpect { status { isNotFound() } }
        }
        assertEquals(3L, jdbc.queryForObject("select count(*) from platform_audit_events where actor_account_id=? and event_type='ADMIN_ACCOUNT_DELETED'", Long::class.java, admin))
    }

    @Test
    fun `deletion requires admin access and rejects admin targets and self deletion`() {
        val admin = account("ADMIN")
        val target = account()
        val otherAdmin = account("ADMIN")
        val customer = token(account())
        mvc.delete("/api/v1/admin/accounts/$target").andExpect { status { isUnauthorized() } }
        mvc.delete("/api/v1/admin/accounts/$target") { header("Authorization", "Bearer $customer") }
            .andExpect { status { isForbidden() } }
        for (id in listOf(admin, otherAdmin)) {
            mvc.delete("/api/v1/admin/accounts/$id") { header("Authorization", "Bearer ${token(admin)}") }
                .andExpect { status { isForbidden() } }
            assertEquals(1L, count("accounts", "id", id))
        }
        assertEquals(1L, count("accounts", "id", target))
    }

    @Test
    fun `self service deletion still rejects inactive accounts in the database`() {
        val target = account(status = "SUSPENDED")
        assertTrue(runCatching {
            jdbc.queryForList("select delete_marketplace_account(?, ?)", target, UUID.randomUUID())
        }.isFailure)
        assertEquals(1L, count("accounts", "id", target))
    }

    companion object {
        @Container @ServiceConnection @JvmStatic val postgres = PostgreSQLContainer("postgres:17-alpine")
    }
}
