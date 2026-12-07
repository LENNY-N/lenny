package com.skilledservices.platform.communication.infrastructure.websocket

import com.skilledservices.platform.communication.application.ChatEvent
import com.skilledservices.platform.identity.domain.AccountStatus
import com.skilledservices.platform.identity.domain.AccountStore
import org.springframework.scheduling.annotation.Async
import org.springframework.scheduling.annotation.Scheduled
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken
import org.springframework.stereotype.Component
import org.springframework.transaction.event.TransactionalEventListener
import org.springframework.web.socket.CloseStatus
import org.springframework.web.socket.PingMessage
import org.springframework.web.socket.TextMessage
import org.springframework.web.socket.WebSocketMessage
import org.springframework.web.socket.WebSocketSession
import org.springframework.web.socket.handler.ConcurrentWebSocketSessionDecorator
import org.springframework.web.socket.handler.TextWebSocketHandler
import tools.jackson.databind.ObjectMapper
import java.io.IOException
import java.time.Clock
import java.time.Instant
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

@Component
class ChatSocketHandler(
    private val accounts: AccountStore,
    private val clock: Clock,
    private val json: ObjectMapper,
) : TextWebSocketHandler() {
    private data class Connection(val socket: WebSocketSession, val expiresAt: Instant, val credentialVersion: Int)

    private val connections = ConcurrentHashMap<UUID, List<Connection>>()

    override fun afterConnectionEstablished(session: WebSocketSession) {
        val jwt = (session.principal as? JwtAuthenticationToken)?.token
        val accountId = jwt?.subject?.let(UUID::fromString)
        val expiresAt = jwt?.expiresAt
        val version = jwt?.getClaim<Number>("credentialVersion")?.toInt()
        if (accountId == null || expiresAt == null || version == null || !expiresAt.isAfter(clock.instant())) {
            session.close(CloseStatus.POLICY_VIOLATION)
            return
        }
        session.textMessageSizeLimit = 1024
        session.binaryMessageSizeLimit = 1024
        val socket = ConcurrentWebSocketSessionDecorator(session, 2000, 8192)
        val connection = Connection(socket, expiresAt, version)
        var accepted = false
        connections.compute(accountId) { _, previous ->
            val active = previous.orEmpty().filter { it.socket.isOpen }
            accepted = active.size < 5 && session.isOpen
            if (accepted) active + connection else active.ifEmpty { null }
        }
        if (accepted) send(socket, TextMessage("""{"type":"CHAT_READY"}"""))
        else close(socket, CloseStatus.POLICY_VIOLATION)
    }

    override fun afterConnectionClosed(session: WebSocketSession, status: CloseStatus) {
        val principal = session.principal as? JwtAuthenticationToken ?: return
        val accountId = UUID.fromString(principal.token.subject)
        connections.computeIfPresent(accountId) { _, active ->
            active.filterNot { it.socket.id == session.id }.ifEmpty { null }
        }
    }

    override fun handleTextMessage(session: WebSocketSession, message: TextMessage) {
        session.close(CloseStatus.POLICY_VIOLATION)
    }

    @Async("chatSocketExecutor")
    @TransactionalEventListener
    fun onChatEvent(event: ChatEvent) {
        val payload = mutableMapOf<String, Any>(
            "type" to event.type.name,
            "conversationId" to event.conversationId,
        )
        event.messageId?.let { payload["messageId"] = it }
        val message = TextMessage(json.writeValueAsString(payload))
        for (accountId in listOf(event.firstAccountId, event.secondAccountId)) {
            val sessions = connections[accountId] ?: continue
            val account = accounts.findById(accountId)
            for (connection in sessions) {
                if (account?.status != AccountStatus.ACTIVE || account.credentialVersion != connection.credentialVersion ||
                    !connection.expiresAt.isAfter(clock.instant())) {
                    close(connection.socket, CloseStatus.POLICY_VIOLATION)
                } else {
                    send(connection.socket, message)
                }
            }
        }
    }

    @Async("chatSocketExecutor")
    @Scheduled(fixedDelay = 25_000)
    fun heartbeat() {
        val now = clock.instant()
        connections.values.flatten().forEach {
            if (it.expiresAt.isAfter(now)) send(it.socket, PingMessage())
            else close(it.socket, CloseStatus.POLICY_VIOLATION)
        }
    }

    private fun send(session: WebSocketSession, message: WebSocketMessage<*>) {
        try {
            session.sendMessage(message)
        } catch (_: IOException) {
            close(session, CloseStatus.SERVER_ERROR)
        } catch (_: IllegalStateException) {
            close(session, CloseStatus.SERVER_ERROR)
        }
    }

    private fun close(session: WebSocketSession, status: CloseStatus) {
        try {
            session.close(status)
        } catch (_: IOException) {
            // The transport may already have disconnected.
        } finally {
            afterConnectionClosed(session, status)
        }
    }
}
