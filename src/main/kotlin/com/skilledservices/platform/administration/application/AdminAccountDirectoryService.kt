package com.skilledservices.platform.administration.application

import com.skilledservices.platform.identity.domain.*
import com.skilledservices.platform.profiles.domain.*
import com.skilledservices.platform.shared.api.PageResponse
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate
import org.springframework.security.access.AccessDeniedException
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.time.Instant
import java.time.LocalDate
import java.util.UUID

enum class AdminVerificationType { CUSTOMER, PROVIDER }
enum class AdminVerificationStatus { NOT_SUBMITTED, PENDING, APPROVED, REJECTED }
data class AdminVerificationSummary(val id: UUID, val type: String, val status: AdminVerificationStatus, val submittedAt: Instant?, val reviewedAt: Instant?)
data class AdminAccountSummary(val id: UUID, val fullName: String?, val email: String?, val phone: String?, val status: AccountStatus,
    val roles: List<String>, val marketplaceMode: String?, val emailVerified: Boolean, val phoneVerified: Boolean,
    val createdAt: Instant, val updatedAt: Instant, val verifications: List<AdminVerificationSummary>)
data class AdminCustomerProfile(val fullName: String, val serviceArea: String, val preferredLanguage: String, val setupComplete: Boolean)
data class AdminProviderProfile(val fullName: String?, val professionalTitle: String?, val professionalDescription: String,
    val skills: Set<String>, val experienceYears: Int, val serviceArea: String, val pricingSummary: String,
    val qualificationSummary: String?, val portfolioSummary: String?, val qualifications: List<ProviderQualification>,
    val previousWork: List<ProviderWorkSample>, val setupComplete: Boolean)
data class AdminAccountDetail(val account: AdminAccountSummary, val dateOfBirth: LocalDate?, val gender: AccountGender?,
    val customerProfile: AdminCustomerProfile?, val providerProfile: AdminProviderProfile?)

/** Read model for administration; never returns persistence entities or identity credentials. */
@Service
class AdminAccountDirectoryService(
    private val jdbc: NamedParameterJdbcTemplate,
    private val accounts: AccountStore,
    private val customers: CustomerProfileStore,
    private val providers: ProviderProfileStore,
) {
    private fun authorize(adminId: UUID) {
        val admin = accounts.findById(adminId)
        if (admin == null || admin.status != AccountStatus.ACTIVE || AccountRole.ADMIN !in admin.roles)
            throw AccessDeniedException("Administrator access required")
    }

    @Transactional(readOnly = true, isolation = org.springframework.transaction.annotation.Isolation.REPEATABLE_READ)
    fun list(adminId: UUID, search: String?, role: AccountRole?, status: AccountStatus?, verificationType: AdminVerificationType?,
        verificationStatus: AdminVerificationStatus?, page: Int, size: Int): PageResponse<AdminAccountSummary> {
        authorize(adminId)
        require(page >= 0 && size in 1..100)
        val params = mutableMapOf<String, Any>("limit" to size, "offset" to page.toLong() * size)
        val conditions = mutableListOf("not a.history_only")
        if (!search.isNullOrBlank()) {
            val text = search.trim()
            params["search"] = "%" + text.lowercase().replace("!", "!!").replace("%", "!%").replace("_", "!_") + "%"
            params["exactId"] = text.lowercase()
            conditions += "(lower(a.email) like :search escape '!' or lower(a.phone) like :search escape '!' or lower(c.full_name) like :search escape '!' or lower(p.full_name) like :search escape '!' or a.id::text = :exactId)"
        }
        if (role != null) { params["role"] = role.name; conditions += "exists (select 1 from account_roles r where r.account_id=a.id and r.role=:role)" }
        if (status != null) { params["status"] = status.name; conditions += "a.status=:status" }
        val typeCondition = if (verificationType == null) "" else " and v.subject_role=:verificationType".also { params["verificationType"] = verificationType.name }
        if (verificationStatus == AdminVerificationStatus.NOT_SUBMITTED) {
            conditions += if (verificationType == null)
                "(not exists (select 1 from marketplace_verifications v where v.account_id=a.id) or exists (select 1 from marketplace_verifications v where v.account_id=a.id and v.submitted_at is null))"
            else "not exists (select 1 from marketplace_verifications v where v.account_id=a.id$typeCondition and v.submitted_at is not null)"
            // A type-specific missing submission must belong to an account eligible for that type.
            if (verificationType != null) {
                params["verificationRole"] = if (verificationType == AdminVerificationType.PROVIDER) "SERVICE_PROVIDER" else "CUSTOMER"
                conditions += "(exists (select 1 from account_roles r where r.account_id=a.id and r.role=:verificationRole) or exists (select 1 from marketplace_verifications v where v.account_id=a.id$typeCondition))"
            }
        } else if (verificationType != null || verificationStatus != null) {
            val state = if (verificationStatus == null) "" else " and v.submitted_at is not null and v.status=:verificationStatus".also { params["verificationStatus"] = verificationStatus.name }
            conditions += "exists (select 1 from marketplace_verifications v where v.account_id=a.id$typeCondition$state)"
        }
        val from = "from accounts a left join customer_profiles c on c.account_id=a.id left join provider_profiles p on p.account_id=a.id where ${conditions.joinToString(" and ")}"
        val total = jdbc.queryForObject("select count(*) $from", params, Long::class.java) ?: 0L
        val rows = jdbc.query("select a.id, coalesce(nullif(p.full_name,''),nullif(c.full_name,'')) as full_name, a.email,a.phone,a.status,a.marketplace_mode,a.email_verified,a.phone_verified,a.created_at,a.updated_at $from order by a.created_at desc,a.id desc limit :limit offset :offset", params) { rs, _ ->
            AdminAccountSummary(rs.getObject("id", UUID::class.java), rs.getString("full_name"), rs.getString("email"), rs.getString("phone"),
                AccountStatus.valueOf(rs.getString("status")), emptyList(), rs.getString("marketplace_mode"), rs.getBoolean("email_verified"),rs.getBoolean("phone_verified"),
                rs.getTimestamp("created_at").toInstant(),rs.getTimestamp("updated_at").toInstant(),emptyList())
        }
        val items = enrich(rows)
        val pages = if (total == 0L) 0 else ((total + size - 1) / size).toInt()
        return PageResponse(items,page,size,total,pages,page.toLong()+1 < pages)
    }

    private fun enrich(rows: List<AdminAccountSummary>): List<AdminAccountSummary> {
        if (rows.isEmpty()) return rows
        val params = mapOf("ids" to rows.map { it.id })
        val roles = jdbc.query("select account_id,role from account_roles where account_id in (:ids) order by role", params) { rs,_ -> rs.getObject("account_id", UUID::class.java) to rs.getString("role") }.groupBy({it.first},{it.second})
        val verification = jdbc.query("select id,account_id,subject_role,status,submitted_at,reviewed_at from marketplace_verifications where account_id in (:ids) order by subject_role", params) { rs,_ ->
            rs.getObject("account_id", UUID::class.java) to AdminVerificationSummary(rs.getObject("id",UUID::class.java),rs.getString("subject_role"),
                if(rs.getTimestamp("submitted_at")==null) AdminVerificationStatus.NOT_SUBMITTED else AdminVerificationStatus.valueOf(rs.getString("status")),
                rs.getTimestamp("submitted_at")?.toInstant(),rs.getTimestamp("reviewed_at")?.toInstant())
        }.groupBy({it.first},{it.second})
        return rows.map { it.copy(roles=roles[it.id].orEmpty(),verifications=verification[it.id].orEmpty()) }
    }

    @Transactional(readOnly = true, isolation = org.springframework.transaction.annotation.Isolation.REPEATABLE_READ)
    fun detail(adminId: UUID, accountId: UUID): AdminAccountDetail {
        authorize(adminId)
        if (jdbc.queryForObject("select count(*) from accounts where id=:id and not history_only", mapOf("id" to accountId), Long::class.java) != 1L) throw AccountNotFoundException()
        val account = accounts.findById(accountId) ?: throw AccountNotFoundException()
        val customer = customers.findByAccountId(accountId)
        val provider = providers.findByAccountId(accountId)
        val summary = AdminAccountSummary(account.id,provider?.fullName?.takeIf { it.isNotBlank() } ?: customer?.fullName,account.email,account.phone,account.status,
            emptyList(),account.marketplaceMode?.name,account.emailVerified,account.phoneVerified,account.createdAt,account.updatedAt,emptyList())
        return AdminAccountDetail(enrich(listOf(summary)).single(),account.dateOfBirth,account.gender,
            customer?.let { AdminCustomerProfile(it.fullName,it.serviceAreaName,it.preferredLanguage,it.setupComplete) },
            provider?.let { AdminProviderProfile(it.fullName,it.professionalTitle,it.professionalDescription,it.skills,it.experienceYears,it.serviceArea,it.pricingSummary,it.qualificationSummary,it.portfolioSummary,it.qualifications,it.previousWork,it.setupComplete) })
    }
}
