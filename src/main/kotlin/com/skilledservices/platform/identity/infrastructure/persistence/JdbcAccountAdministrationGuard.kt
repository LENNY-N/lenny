package com.skilledservices.platform.identity.infrastructure.persistence

import com.skilledservices.platform.identity.domain.AccountAdministrationGuard
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.stereotype.Repository
import org.springframework.transaction.annotation.Propagation
import org.springframework.transaction.annotation.Transactional
import java.util.UUID

@Repository
class JdbcAccountAdministrationGuard(private val jdbc: JdbcTemplate) : AccountAdministrationGuard {
    @Transactional(propagation = Propagation.MANDATORY)
    override fun lock() {
        // A transaction-scoped PostgreSQL lock also coordinates multiple application instances.
        // Role and status mutations must acquire it before reading the acting administrator.
        jdbc.execute("select pg_advisory_xact_lock(1279610446, 1)")
    }

    override fun isCurrentAccount(accountId: UUID): Boolean = jdbc.queryForObject(
        "select exists(select 1 from accounts where id=? and not history_only)", Boolean::class.java, accountId,
    ) == true

    override fun countOtherActiveAdmins(accountId: UUID): Long = jdbc.queryForObject(
        """select count(*) from accounts a where a.id<>? and a.status='ACTIVE'
            and not a.history_only and a.marketplace_mode is null
            and exists(select 1 from account_roles r where r.account_id=a.id and r.role='ADMIN')""",
        Long::class.java, accountId,
    ) ?: 0L
}
