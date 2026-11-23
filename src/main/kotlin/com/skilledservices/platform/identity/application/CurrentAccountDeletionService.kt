package com.skilledservices.platform.identity.application

import com.skilledservices.platform.identity.domain.AccountDeletionForbiddenException
import com.skilledservices.platform.identity.domain.AccountNotFoundException
import com.skilledservices.platform.identity.domain.AccountRole
import com.skilledservices.platform.identity.domain.AccountStatus
import com.skilledservices.platform.identity.domain.AccountStore
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.util.UUID

@Service
class CurrentAccountDeletionService(
    private val accounts: AccountStore,
    private val jdbc: JdbcTemplate,
) {
    @Transactional
    fun delete(accountId: UUID) {
        val account = accounts.findByIdForUpdate(accountId) ?: throw AccountNotFoundException()
        if (account.status != AccountStatus.ACTIVE || AccountRole.ADMIN in account.roles ||
            account.roles.none { it == AccountRole.CUSTOMER || it == AccountRole.SERVICE_PROVIDER }
        ) throw AccountDeletionForbiddenException()

        jdbc.queryForList("select delete_marketplace_account(?, ?)", accountId, UUID.randomUUID())
    }
}
