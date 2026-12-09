package com.skilledservices.platform.administration.application

import com.skilledservices.platform.identity.domain.AccountDeletionForbiddenException
import com.skilledservices.platform.identity.domain.AccountNotFoundException
import com.skilledservices.platform.identity.domain.AccountRole
import com.skilledservices.platform.identity.domain.AccountStatus
import com.skilledservices.platform.identity.domain.AccountStore
import com.skilledservices.platform.shared.events.PlatformAuditCommand
import com.skilledservices.platform.shared.events.PlatformAuditPort
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.security.access.AccessDeniedException
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.util.UUID

@Service
class AdminAccountDeletionService(
    private val accounts: AccountStore,
    private val jdbc: JdbcTemplate,
    private val audit: PlatformAuditPort,
) {
    @Transactional
    fun delete(adminId: UUID, accountId: UUID) {
        val admin = accounts.findById(adminId)
        if (admin == null || admin.status != AccountStatus.ACTIVE || AccountRole.ADMIN !in admin.roles)
            throw AccessDeniedException("Administrator access required")
        val account = accounts.findByIdForUpdate(accountId) ?: throw AccountNotFoundException()
        if (adminId == accountId || AccountRole.ADMIN in account.roles ||
            account.roles.none { it == AccountRole.CUSTOMER || it == AccountRole.SERVICE_PROVIDER }
        ) throw AccountDeletionForbiddenException()

        val anonymousId = UUID.randomUUID()
        jdbc.queryForList("select delete_marketplace_account(?, ?, ?)", accountId, anonymousId, adminId)
        audit.record(PlatformAuditCommand(adminId, "ADMIN_ACCOUNT_DELETED", "ACCOUNT", anonymousId))
    }
}
