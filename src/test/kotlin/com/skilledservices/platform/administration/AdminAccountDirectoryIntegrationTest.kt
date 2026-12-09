package com.skilledservices.platform.administration

import com.skilledservices.platform.administration.application.*
import com.skilledservices.platform.identity.domain.*
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.testcontainers.service.connection.ServiceConnection
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.security.access.AccessDeniedException
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.get
import org.springframework.transaction.annotation.Transactional
import org.testcontainers.junit.jupiter.Container
import org.testcontainers.junit.jupiter.Testcontainers
import org.testcontainers.postgresql.PostgreSQLContainer
import java.time.Instant
import java.util.UUID
import kotlin.test.*

@SpringBootTest
@AutoConfigureMockMvc
@Testcontainers
@Transactional
class AdminAccountDirectoryIntegrationTest {
    @Autowired lateinit var reporting: AdministrationReportingService
    @Autowired lateinit var verificationStore: com.skilledservices.platform.profiles.domain.MarketplaceVerificationStore
    @Autowired lateinit var directory: AdminAccountDirectoryService
    @Autowired lateinit var jdbc: JdbcTemplate
    @Autowired lateinit var mvc: MockMvc
    @Autowired lateinit var accounts: AccountStore
    @Autowired lateinit var tokens: AccessTokenPort

    private fun account(role: String = "CUSTOMER", status: String = "ACTIVE", suffix: String = UUID.randomUUID().toString()): UUID {
        val id = UUID.randomUUID()
        jdbc.update("insert into accounts(id,email,password_hash,status,email_verified,phone_verified,credential_version,created_at,updated_at) values (?,?,'hidden-hash',?,true,false,1,now(),now())",id,"$suffix@example.test",status)
        jdbc.update("insert into account_roles(account_id,role) values (?,?)",id,role)
        return id
    }
    private fun verification(id: UUID, type: String, submitted: Boolean) {
        jdbc.update("insert into marketplace_verifications(id,account_id,subject_role,status,submitted_at,created_at,updated_at) values (?,?,?,'PENDING',?,now(),now())",UUID.randomUUID(),id,type,if(submitted) java.sql.Timestamp.from(Instant.now()) else null)
    }
    private fun list(admin: UUID, search: String? = null, type: AdminVerificationType? = null, state: AdminVerificationStatus? = null, page: Int = 0, size: Int = 20) = directory.list(admin,search,null,null,type,state,page,size)
    private fun access(id: UUID) = tokens.issue(accounts.findById(id)!!,UUID.randomUUID(),Instant.now()).value

    @Test fun `search includes accounts without profiles and escapes wildcard input`() {
        val admin=account("ADMIN");val id=account(suffix="literal%_marker")
        assertEquals(listOf(id),list(admin,"literal%_marker").items.map{it.id})
        assertEquals(id,list(admin,id.toString()).items.single().id)
        assertTrue(list(admin,"not-a-real-person").items.isEmpty())
        val detail=directory.detail(admin,id)
        assertNull(detail.customerProfile);assertNull(detail.providerProfile)
        assertTrue(detail.account.verifications.isEmpty())
    }
    @Test fun `verification type and status apply to the same record without duplicate rows`() {
        val admin=account("ADMIN");val id=account("SERVICE_PROVIDER")
        verification(id,"CUSTOMER",true);verification(id,"PROVIDER",false)
        assertTrue(list(admin,id.toString(),AdminVerificationType.PROVIDER,AdminVerificationStatus.PENDING).items.isEmpty())
        val result=list(admin,id.toString(),AdminVerificationType.CUSTOMER,AdminVerificationStatus.PENDING)
        assertEquals(1L,result.totalItems);assertEquals(2,result.items.single().verifications.size)
        assertEquals(id,list(admin,id.toString(),AdminVerificationType.PROVIDER,AdminVerificationStatus.NOT_SUBMITTED).items.single().id)
        assertEquals(id,list(admin,id.toString(),null,AdminVerificationStatus.NOT_SUBMITTED).items.single().id)
    }
    @Test fun `pagination retains real deactivated accounts and ignores anonymous history placeholders`() {
        val admin=account("ADMIN");val marker=UUID.randomUUID().toString()
        repeat(3){account(status=if(it==0) "DEACTIVATED" else "ACTIVE",suffix="$marker-$it")}
        val ghost=account(suffix="$marker-history");jdbc.update("update accounts set history_only=true,email=null,password_hash=null,status='DEACTIVATED',email_verified=false where id=?",ghost)
        val first=list(admin,marker,size=2);val second=list(admin,marker,page=1,size=2)
        assertEquals(3L,first.totalItems);assertTrue(first.hasNext);assertFalse(second.hasNext)
        assertEquals(3,(first.items+second.items).map{it.id}.toSet().size)
        assertTrue((first.items+second.items).any{it.status==AccountStatus.DEACTIVATED})
        assertFailsWith<AccountNotFoundException>{directory.detail(admin,ghost)}
    }
    @Test fun `name search and detail include associated profile data`() {
        val admin=account("ADMIN");val id=account();val name="Directory ${UUID.randomUUID()}"
        jdbc.update("insert into customer_profiles(account_id,full_name,service_area_id,service_area,preferred_language,setup_complete,created_at,updated_at) values (?,?,'bole','Bole','EN',true,now(),now())",id,name)
        assertEquals(id,list(admin,name.lowercase()).items.single().id)
        assertEquals(name,directory.detail(admin,id).customerProfile?.fullName)
    }
    @Test fun `directory requires administrator access and validates requests`() {
        val admin=account("ADMIN");val user=account()
        assertFailsWith<AccessDeniedException>{list(user)}
        mvc.get("/api/v1/admin/accounts").andExpect{status{isUnauthorized()}}
        mvc.get("/api/v1/admin/accounts"){header("Authorization","Bearer ${access(user)}")}.andExpect{status{isForbidden()}}
        mvc.get("/api/v1/admin/accounts?size=101"){header("Authorization","Bearer ${access(admin)}")}.andExpect{status{is4xxClientError()}}
        mvc.get("/api/v1/admin/accounts?verificationStatus=UNKNOWN"){header("Authorization","Bearer ${access(admin)}")}.andExpect{status{isBadRequest()}}
        mvc.get("/api/v1/admin/accounts/${UUID.randomUUID()}"){header("Authorization","Bearer ${access(admin)}")}.andExpect{status{isNotFound()}}
        val response=mvc.get("/api/v1/admin/accounts/$user"){header("Authorization","Bearer ${access(admin)}")}.andExpect{status{isOk()}}.andReturn().response.contentAsString
        assertFalse(response.contains("passwordHash"));assertFalse(response.contains("credentialVersion"));assertFalse(response.contains("hidden-hash"))
    }
    @Test fun `dashboard counts active accounts by role and reflects account changes`() {
        val before = reporting.dashboard()
        val customer = account()
        val provider = account("SERVICE_PROVIDER")
        val dualRole = account("SERVICE_PROVIDER")
        jdbc.update("insert into account_roles(account_id,role) values (?,'CUSTOMER')", dualRole)
        account(status = "SUSPENDED")
        account("SERVICE_PROVIDER", status = "DEACTIVATED")
        account("ADMIN")
        val history = account()
        jdbc.update("update accounts set history_only=true,email=null,password_hash=null,status='DEACTIVATED',email_verified=false where id=?", history)

        val added = reporting.dashboard()
        assertEquals(before.totalCustomers + 2, added.totalCustomers)
        assertEquals(before.totalProviders + 2, added.totalProviders)

        jdbc.update("update accounts set status='SUSPENDED' where id=?", customer)
        jdbc.update("update accounts set status='DEACTIVATED' where id=?", provider)
        val removed = reporting.dashboard()
        assertEquals(before.totalCustomers + 1, removed.totalCustomers)
        assertEquals(before.totalProviders + 1, removed.totalProviders)

        jdbc.update("update accounts set status='ACTIVE' where id=?", customer)
        assertEquals(before.totalCustomers + 2, reporting.dashboard().totalCustomers)
        jdbc.update("delete from accounts where id=?", dualRole)
        assertEquals(before.totalCustomers + 1, reporting.dashboard().totalCustomers)
        assertEquals(before.totalProviders, reporting.dashboard().totalProviders)

        val admin = account("ADMIN")
        val response = mvc.get("/api/v1/admin/dashboard") { header("Authorization", "Bearer ${access(admin)}") }
            .andExpect {
                status { isOk() }
                header { string("Cache-Control", "no-store") }
                jsonPath("$.totalCustomers") { value(before.totalCustomers + 1) }
                jsonPath("$.totalProviders") { value(before.totalProviders) }
            }.andReturn().response
        assertTrue(response.getHeaders("Vary").any { "Authorization" in it.split(',').map(String::trim) })
    }

    @Test fun `dashboard verification totals match the submitted review queue`() {
        val submitted = account()
        val unsubmitted = account()
        val pendingBefore = reporting.dashboard().verificationCounts["PENDING"] ?: 0L
        val queueBefore = verificationStore.findAll(null, com.skilledservices.platform.profiles.domain.MarketplaceVerificationStatus.PENDING, 0, 100).totalItems
        verification(unsubmitted, "CUSTOMER", false)
        assertEquals(pendingBefore, reporting.dashboard().verificationCounts["PENDING"] ?: 0L)
        verification(submitted, "CUSTOMER", true)
        val metrics = reporting.dashboard()
        val queue = verificationStore.findAll(null, com.skilledservices.platform.profiles.domain.MarketplaceVerificationStatus.PENDING, 0, 100)
        assertEquals(pendingBefore + 1, metrics.verificationCounts["PENDING"])
        assertEquals(queueBefore + 1, queue.totalItems)
        assertEquals(queue.totalItems, metrics.verificationCounts["PENDING"])
        assertTrue(queue.items.any { it.accountId == submitted })
        assertFalse(queue.items.any { it.accountId == unsubmitted })
    }
    companion object { @Container @ServiceConnection @JvmStatic val postgres=PostgreSQLContainer("postgres:17-alpine") }
}
