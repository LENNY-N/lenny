package com.skilledservices.platform.identity.application

import com.skilledservices.platform.identity.domain.*
import com.skilledservices.platform.shared.events.PlatformAuditCommand
import com.skilledservices.platform.shared.events.PlatformAuditPort
import org.springframework.stereotype.Service
import org.springframework.security.access.AccessDeniedException
import org.springframework.transaction.annotation.Transactional
import java.time.Clock
import java.util.UUID

@Service
class AccountAdministrationService(
    private val accounts: AccountStore,
    private val sessions: RefreshSessionStore,
    private val audit: PlatformAuditPort,
    private val clock: Clock,
    private val guard: AccountAdministrationGuard,
) {
    @Transactional
    fun changeStatus(adminId: UUID, accountId: UUID, status: AccountStatus): Account {
        authorizeUnderLock(adminId)
        if (adminId == accountId) throw AccountStatusChangeInvalidException("Administrators cannot change their own status through this operation")
        if (!guard.isCurrentAccount(accountId)) throw AccountNotFoundException()
        val account = accounts.findByIdForUpdate(accountId) ?: throw AccountNotFoundException()
        if (account.status == status) return account
        if (status != AccountStatus.ACTIVE) ensureAnotherActiveAdmin(account)
        val now = clock.instant()
        sessions.revokeAllForAccount(accountId, now)
        val updated = accounts.save(account.copy(status = status, credentialVersion = account.credentialVersion + 1, updatedAt = now))
        audit.record(PlatformAuditCommand(adminId, "ACCOUNT_STATUS_CHANGED", "ACCOUNT", accountId))
        return updated
    }

    @Transactional
    fun changeAdminAccess(adminId: UUID, accountId: UUID, enabled: Boolean): AdminAccessChange {
        authorizeUnderLock(adminId)
        if (!guard.isCurrentAccount(accountId)) throw AccountNotFoundException()
        val account = accounts.findByIdForUpdate(accountId) ?: throw AccountNotFoundException()
        if (!enabled && adminId == accountId) {
            throw AdminAccessChangeInvalidException("Ask another administrator to remove your administrator access")
        }
        if ((AccountRole.ADMIN in account.roles) == enabled) return AdminAccessChange(account, false)
        if (enabled && (account.status != AccountStatus.ACTIVE ||
                !(account.emailVerified && account.email != null || account.phoneVerified && account.phone != null))) {
            throw AdminAccessChangeInvalidException("Only active accounts with a verified email or phone can become administrators")
        }
        if (!enabled) ensureAnotherActiveAdmin(account)

        val roles = if (enabled) account.roles + AccountRole.ADMIN
            else (account.roles - AccountRole.ADMIN).ifEmpty { setOf(AccountRole.CUSTOMER) }
        val now = clock.instant()
        sessions.revokeAllForAccount(accountId, now)
        val updated = accounts.save(account.copy(
            roles = roles,
            // A provider's customer-browsing mode must not hide the newly granted ADMIN role.
            marketplaceMode = null,
            credentialVersion = account.credentialVersion + 1,
            updatedAt = now,
        ))
        audit.record(PlatformAuditCommand(adminId,
            if (enabled) "ADMIN_ACCESS_GRANTED" else "ADMIN_ACCESS_REVOKED", "ACCOUNT", accountId))
        return AdminAccessChange(updated, true)
    }

    private fun authorizeUnderLock(adminId: UUID) {
        guard.lock()
        // Recheck after acquiring the lock: a request may have authenticated before another admin demoted it.
        val actor = accounts.findById(adminId)
        if (actor == null || actor.status != AccountStatus.ACTIVE || AccountRole.ADMIN !in actor.activeRoles ||
            !guard.isCurrentAccount(adminId)) throw AccessDeniedException("Administrator access required")
    }

    private fun ensureAnotherActiveAdmin(account: Account) {
        if (account.status == AccountStatus.ACTIVE && AccountRole.ADMIN in account.activeRoles &&
            guard.countOtherActiveAdmins(account.id) == 0L) throw LastActiveAdminException()
    }
}

data class AdminAccessChange(val account: Account, val changed: Boolean)
