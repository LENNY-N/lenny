package com.skilledservices.platform.shared.storage

import org.slf4j.LoggerFactory
import org.springframework.context.annotation.Configuration
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.scheduling.annotation.EnableScheduling
import org.springframework.scheduling.annotation.Scheduled
import org.springframework.stereotype.Component
import org.springframework.transaction.annotation.Transactional

@Configuration
@EnableScheduling
class AccountFileCleanupConfiguration

@Component
class AccountFileCleanup(
    private val jdbc: JdbcTemplate,
    private val storage: ProtectedObjectStorage,
) {
    private val logger = LoggerFactory.getLogger(javaClass)

    @Scheduled(initialDelay = 30_000, fixedDelay = 60_000)
    @Transactional
    fun deletePendingFiles() {
        val keys = jdbc.queryForList(
            """
            select storage_key from account_file_deletions
            where retry_at <= current_timestamp
            order by retry_at, storage_key
            limit 10 for update skip locked
            """.trimIndent(),
            String::class.java,
        )
        for (key in keys.filterNotNull()) {
            try {
                storage.delete(key)
            } catch (_: ProtectedStorageUnavailableException) {
                defer(key)
                continue
            } catch (_: java.io.IOException) {
                defer(key)
                continue
            }
            jdbc.update("delete from account_file_deletions where storage_key = ?", key)
        }
    }

    private fun defer(key: String) {
        jdbc.update(
            "update account_file_deletions set retry_at = current_timestamp + interval '5 minutes' where storage_key = ?",
            key,
        )
        logger.warn("Account file cleanup failed and will retry")
    }
}
