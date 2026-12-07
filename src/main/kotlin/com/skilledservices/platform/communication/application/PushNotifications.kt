package com.skilledservices.platform.communication.application

import com.skilledservices.platform.communication.domain.Notification
import com.skilledservices.platform.identity.domain.InvalidRefreshTokenException
import com.skilledservices.platform.identity.domain.RefreshSessionStore
import com.skilledservices.platform.shared.events.SessionRevoked
import com.skilledservices.platform.shared.events.SessionRotated
import org.springframework.beans.factory.annotation.Value
import org.springframework.context.event.EventListener
import org.springframework.scheduling.annotation.Scheduled
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.time.Clock
import java.util.UUID

enum class PushResult { ACCEPTED, UNREGISTERED, RETRY, REJECTED }
enum class PushStatus { DISABLED, CHECKING, UP, DOWN }

data class PushDeliveryKey(val notificationId: UUID, val installationId: String, val attempt: Int)
data class PushDelivery(
    val key: PushDeliveryKey,
    val accountId: UUID,
    val conversationId: UUID,
    val registeredAt: java.time.Instant,
)

interface PushStore {
    fun register(accountId: UUID, sessionId: UUID, installationId: String, projectId: String)
    fun remove(sessionId: UUID, accountId: UUID)
    fun rotateSession(previousId: UUID, replacementId: UUID)
    fun enqueue(notification: Notification, projectId: String)
    fun claim(): List<PushDeliveryKey>
    fun loadEligible(key: PushDeliveryKey, projectId: String): PushDelivery?
    fun finish(key: PushDeliveryKey)
    fun retry(key: PushDeliveryKey)
    fun removeExpiredRegistration(delivery: PushDelivery)
}

interface PushGateway {
    fun validate(): Boolean
    fun send(delivery: PushDelivery): PushResult
}

@Service
class PushNotifications(
    private val store: PushStore,
    private val sessions: RefreshSessionStore,
    private val gateway: PushGateway,
    private val clock: Clock,
    @param:Value("\${platform.push.enabled}") private val enabled: Boolean,
    @param:Value("\${platform.push.project-id}") private val projectId: String,
) {
    @Volatile
    private var observedStatus = if (enabled) PushStatus.CHECKING else PushStatus.DISABLED

    val status: PushStatus get() = observedStatus

    @Transactional
    fun register(accountId: UUID, sessionId: UUID, installationId: String, androidProject: String) {
        if (androidProject != projectId) throw PushProjectMismatchException()
        val session = sessions.findByIdForUpdate(sessionId)
            ?.takeIf { it.accountId == accountId && it.isUsableAt(clock.instant()) }
            ?: throw InvalidRefreshTokenException()
        store.register(accountId, session.id, installationId, androidProject)
    }

    @Transactional
    fun remove(accountId: UUID, sessionId: UUID) = store.remove(sessionId, accountId)

    @EventListener
    fun onSessionRotated(event: SessionRotated) = store.rotateSession(event.previousId, event.replacementId)

    @EventListener
    fun onSessionRevoked(event: SessionRevoked) = store.remove(event.sessionId, event.accountId)

    fun enqueue(notification: Notification) {
        if (enabled && notification.type == "MESSAGE_RECEIVED" && notification.relatedEntityId != null) {
            store.enqueue(notification, projectId)
        }
    }

    @Scheduled(initialDelay = 1000, fixedDelay = 300_000)
    fun refreshHealth() {
        if (enabled) observedStatus = if (gateway.validate()) PushStatus.UP else PushStatus.DOWN
    }

    @Scheduled(initialDelay = 1000, fixedDelay = 5000)
    fun deliver() {
        if (status != PushStatus.UP) return
        for (key in store.claim()) {
            val delivery = store.loadEligible(key, projectId)
            when (if (delivery == null) PushResult.REJECTED else gateway.send(delivery)) {
                PushResult.UNREGISTERED -> {
                    store.removeExpiredRegistration(checkNotNull(delivery))
                    store.finish(key)
                }
                PushResult.RETRY -> if (key.attempt < 6) store.retry(key) else store.finish(key)
                PushResult.ACCEPTED, PushResult.REJECTED -> store.finish(key)
            }
        }
    }
}

class PushProjectMismatchException : com.skilledservices.platform.communication.domain.CommunicationException(
    "PUSH_PROJECT_MISMATCH", "This app belongs to a different Firebase project",
)
