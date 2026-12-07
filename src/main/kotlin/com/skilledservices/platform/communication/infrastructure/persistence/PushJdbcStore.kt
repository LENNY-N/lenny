package com.skilledservices.platform.communication.infrastructure.persistence

import com.skilledservices.platform.communication.application.PushDelivery
import com.skilledservices.platform.communication.application.PushDeliveryKey
import com.skilledservices.platform.communication.application.PushStore
import com.skilledservices.platform.communication.domain.Notification
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.stereotype.Repository
import java.time.OffsetDateTime
import java.time.ZoneOffset
import java.util.UUID

@Repository
class PushJdbcStore(private val jdbc: JdbcTemplate) : PushStore {
    override fun register(accountId: UUID, sessionId: UUID, installationId: String, projectId: String) {
        jdbc.update("delete from push_devices where session_id = ? and installation_id <> ?", sessionId, installationId)
        jdbc.update(
            """
            insert into push_devices (installation_id, account_id, session_id, project_id, registered_at)
            values (?, ?, ?, ?, now())
            on conflict (installation_id) do update set account_id = excluded.account_id,
                session_id = excluded.session_id, project_id = excluded.project_id, registered_at = excluded.registered_at
            """.trimIndent(), installationId, accountId, sessionId, projectId,
        )
    }

    override fun remove(sessionId: UUID, accountId: UUID) {
        jdbc.update("delete from push_devices where session_id = ? and account_id = ?", sessionId, accountId)
    }

    override fun rotateSession(previousId: UUID, replacementId: UUID) {
        jdbc.update("update push_devices set session_id = ? where session_id = ?", replacementId, previousId)
    }

    override fun enqueue(notification: Notification, projectId: String) {
        jdbc.update(
            """
            insert into push_deliveries (notification_id, installation_id, next_attempt_at)
            select ?, installation_id, now() from push_devices where account_id = ? and project_id = ?
            """.trimIndent(), notification.id, notification.recipientAccountId, projectId,
        )
    }

    override fun claim(): List<PushDeliveryKey> = jdbc.query(
        """
        with due as (
            select notification_id, installation_id from push_deliveries where next_attempt_at <= now()
            order by next_attempt_at limit 10 for update skip locked
        )
        update push_deliveries as delivery
        set next_attempt_at = now() + interval '2 minutes', attempts = attempts + 1
        from due where delivery.notification_id = due.notification_id and delivery.installation_id = due.installation_id
        returning delivery.notification_id, delivery.installation_id, delivery.attempts
        """.trimIndent(),
    ) { row, _ ->
        PushDeliveryKey(row.getObject("notification_id", UUID::class.java), row.getString("installation_id"), row.getInt("attempts"))
    }

    override fun loadEligible(key: PushDeliveryKey, projectId: String): PushDelivery? = jdbc.query(
        """
        select d.account_id, n.related_entity_id, d.registered_at
        from push_deliveries queued
        join notifications n on n.id = queued.notification_id
        join push_devices d on d.installation_id = queued.installation_id and d.account_id = n.recipient_account_id
        join refresh_sessions s on s.id = d.session_id and s.account_id = d.account_id
        join accounts a on a.id = d.account_id
        left join account_preferences p on p.account_id = d.account_id
        where n.id = ? and d.installation_id = ? and queued.attempts = ? and d.project_id = ? and n.read_at is null
            and n.created_at > now() - interval '1 hour' and a.status = 'ACTIVE'
            and s.revoked_at is null and s.expires_at > now()
            and s.credential_version = a.credential_version
            and coalesce(p.communication_notifications_enabled, true)
        """.trimIndent(),
        { row, _ ->
            PushDelivery(key, row.getObject("account_id", UUID::class.java), row.getObject("related_entity_id", UUID::class.java),
                row.getObject("registered_at", OffsetDateTime::class.java).toInstant())
        }, key.notificationId, key.installationId, key.attempt, projectId,
    ).firstOrNull()

    override fun finish(key: PushDeliveryKey) {
        jdbc.update("delete from push_deliveries where notification_id = ? and installation_id = ? and attempts = ?",
            key.notificationId, key.installationId, key.attempt)
    }

    override fun retry(key: PushDeliveryKey) {
        jdbc.update(
            """
            update push_deliveries set next_attempt_at = now() + ? * interval '1 minute'
            where notification_id = ? and installation_id = ? and attempts = ?
            """.trimIndent(), 1 shl (key.attempt - 1), key.notificationId, key.installationId, key.attempt,
        )
    }

    override fun removeExpiredRegistration(delivery: PushDelivery) {
        jdbc.update("delete from push_devices where installation_id = ? and account_id = ? and registered_at = ?",
            delivery.key.installationId, delivery.accountId, delivery.registeredAt.atOffset(ZoneOffset.UTC))
    }
}
