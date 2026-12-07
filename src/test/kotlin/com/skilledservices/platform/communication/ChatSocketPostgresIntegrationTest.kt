package com.skilledservices.platform.communication

import com.skilledservices.platform.identity.domain.AccessTokenPort
import com.skilledservices.platform.identity.domain.AccountRole
import com.skilledservices.platform.identity.domain.AccountStore
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.test.web.server.LocalServerPort
import org.springframework.boot.testcontainers.service.connection.ServiceConnection
import org.springframework.jdbc.core.JdbcTemplate
import org.testcontainers.junit.jupiter.Container
import org.testcontainers.junit.jupiter.Testcontainers
import org.testcontainers.postgresql.PostgreSQLContainer
import tools.jackson.databind.ObjectMapper
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.net.http.WebSocket
import java.net.http.WebSocketHandshakeException
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.util.UUID
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ExecutionException
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@Testcontainers
class ChatSocketPostgresIntegrationTest {
    @LocalServerPort private var port = 0
    @Autowired private lateinit var jdbc: JdbcTemplate
    @Autowired private lateinit var accounts: AccountStore
    @Autowired private lateinit var tokens: AccessTokenPort
    @Autowired private lateinit var json: ObjectMapper

    private val http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build()
    private val socketUri get() = URI("ws://localhost:$port/api/v1/me/chat-stream")

    @Test
    fun `socket upgrade requires a valid bearer token`() {
        for (token in listOf(null, "invalid")) {
            val builder = http.newWebSocketBuilder().connectTimeout(Duration.ofSeconds(5))
            token?.let { builder.header("Authorization", "Bearer $it") }
            val failure = assertFailsWith<ExecutionException> {
                builder.buildAsync(socketUri, Inbox()).get(5, TimeUnit.SECONDS)
            }
            assertEquals(401, (failure.cause as WebSocketHandshakeException).response.statusCode())
        }
    }

    @Test
    fun `only participants receive saved message events and blocked messages emit nothing`() {
        val customer = account(AccountRole.CUSTOMER)
        val provider = account(AccountRole.SERVICE_PROVIDER)
        val unrelated = account(AccountRole.CUSTOMER)
        val conversation = createConversation(customer, provider)
        val customerInbox = Inbox()
        val providerInbox = Inbox()
        val unrelatedInbox = Inbox()
        val sockets = mutableListOf<WebSocket>()
        val messagePath = "/api/v1/me/conversations/$conversation/messages"
        try {
            sockets += connect(customer, customerInbox)
            sockets += connect(provider, providerInbox)
            sockets += connect(unrelated, unrelatedInbox)

            val send = request("POST", messagePath, customer, """{"body":"Please bring the parts."}""")
            assertEquals(201, send.statusCode())
            val messageId = json.readTree(send.body()).get("id").asText()
            for (inbox in listOf(customerInbox, providerInbox)) {
                val event = json.readTree(inbox.messages.poll(5, TimeUnit.SECONDS) ?: error("Missing message event"))
                assertEquals("MESSAGE_CREATED", event.get("type").asText())
                assertEquals(conversation.toString(), event.get("conversationId").asText())
                assertEquals(messageId, event.get("messageId").asText())
                assertEquals(3, event.size())
            }
            val history = request("GET", messagePath, provider)
            assertEquals(200, history.statusCode())
            assertEquals(messageId, json.readTree(history.body()).path("items").path(0).path("id").asText())
            assertEquals(403, request("GET", messagePath, unrelated).statusCode())
            assertNull(unrelatedInbox.messages.poll(300, TimeUnit.MILLISECONDS))

            jdbc.update("insert into user_blocks(blocker_account_id, blocked_account_id, created_at) values (?,?,now())", provider, customer)
            val blocked = request("POST", messagePath, customer, """{"body":"This must not be sent."}""")
            assertEquals(409, blocked.statusCode())
            assertNull(customerInbox.messages.poll(300, TimeUnit.MILLISECONDS))
            assertNull(providerInbox.messages.poll(300, TimeUnit.MILLISECONDS))
        } finally {
            sockets.forEach(WebSocket::abort)
        }
    }

    @Test
    fun `concurrent retries persist and publish one message`() {
        val customer = account(AccountRole.CUSTOMER)
        val provider = account(AccountRole.SERVICE_PROVIDER)
        val conversation = createConversation(customer, provider)
        val messagePath = "/api/v1/me/conversations/$conversation/messages"
        val clientMessage = UUID.randomUUID()
        val content = """{"body":"Please bring the parts.","clientMessageId":"$clientMessage"}"""
        val inbox = Inbox()
        val socket = connect(provider, inbox)
        try {
            val responses = List(2) {
                CompletableFuture.supplyAsync { request("POST", messagePath, customer, content) }
            }.map { it.get(10, TimeUnit.SECONDS) }
            responses.forEach { assertEquals(201, it.statusCode(), it.body()) }
            val original = json.readTree(responses[0].body())
            assertEquals(original, json.readTree(responses[1].body()))

            val event = json.readTree(inbox.messages.poll(5, TimeUnit.SECONDS) ?: error("Missing message event"))
            assertEquals(original.path("id").stringValue(), event.path("messageId").stringValue())
            assertEquals("MESSAGE_CREATED", event.path("type").stringValue())
            assertNull(inbox.messages.poll(300, TimeUnit.MILLISECONDS))
            assertEquals(1L, jdbc.queryForObject("select count(*) from messages where conversation_id=?", Long::class.java, conversation))
            assertEquals(1L, jdbc.queryForObject("select count(*) from notifications where related_entity_id=?", Long::class.java, conversation))

            val conflicting = request("POST", messagePath, customer, content.replace("the parts", "a drill"))
            assertEquals(409, conflicting.statusCode())
            assertEquals("MESSAGE_IDEMPOTENCY_CONFLICT", json.readTree(conflicting.body()).path("code").stringValue())
            assertEquals(201, request("POST", messagePath, provider, content).statusCode())
            assertEquals(200, request("POST", "/api/v1/me/conversations/$conversation/close", customer).statusCode())
            val closedRetry = request("POST", messagePath, customer, content)
            assertEquals(201, closedRetry.statusCode())
            assertEquals(original, json.readTree(closedRetry.body()))
        } finally {
            socket.abort()
        }
    }

    @Test
    fun `conversation state changes notify only participants and preserve history`() {
        val customer = account(AccountRole.CUSTOMER)
        val provider = account(AccountRole.SERVICE_PROVIDER)
        val unrelated = account(AccountRole.CUSTOMER)
        val conversation = createConversation(customer, provider)
        val path = "/api/v1/me/conversations/$conversation"
        val messagePath = "$path/messages"
        val customerInbox = Inbox()
        val providerInbox = Inbox()
        val unrelatedInbox = Inbox()
        val sockets = mutableListOf<WebSocket>()
        try {
            sockets += connect(customer, customerInbox)
            sockets += connect(provider, providerInbox)
            sockets += connect(unrelated, unrelatedInbox)

            fun assertEvent(type: String, expectedFields: Int = 2) {
                for (inbox in listOf(customerInbox, providerInbox)) {
                    val payload = json.readTree(inbox.messages.poll(5, TimeUnit.SECONDS) ?: error("Missing $type"))
                    assertEquals(type, payload.path("type").stringValue())
                    assertEquals(conversation.toString(), payload.path("conversationId").stringValue())
                    assertEquals(expectedFields, payload.size())
                }
            }

            assertEquals(201, request("POST", messagePath, customer, """{"body":"Please bring a drill."}""").statusCode())
            assertEvent("MESSAGE_CREATED", expectedFields = 3)

            val blocks = "/api/v1/me/blocks"
            assertEquals(201, request("POST", blocks, provider, """{"blockedAccountId":"$customer"}""").statusCode())
            assertEvent("USER_BLOCKED")
            assertEquals(201, request("POST", blocks, customer, """{"blockedAccountId":"$provider"}""").statusCode())
            assertEvent("USER_BLOCKED")

            assertEquals(204, request("DELETE", "$blocks/$customer", provider).statusCode())
            assertEvent("USER_UNBLOCKED")
            assertEquals(true, json.readTree(request("GET", path, provider).body()).path("isBlocked").asBoolean())

            assertEquals(204, request("DELETE", "$blocks/$provider", customer).statusCode())
            assertEvent("USER_UNBLOCKED")
            assertEquals(false, json.readTree(request("GET", path, provider).body()).path("isBlocked").asBoolean())

            assertEquals(403, request("POST", "$path/close", unrelated).statusCode())
            val closed = request("POST", "$path/close", customer)
            assertEquals(200, closed.statusCode())
            assertEquals("CLOSED", json.readTree(closed.body()).path("state").stringValue())
            assertEvent("CONVERSATION_CLOSED")
            assertEquals(200, request("POST", "$path/close", provider).statusCode())
            assertEquals("CLOSED", json.readTree(request("GET", path, provider).body()).path("state").stringValue())
            val denied = request("POST", messagePath, provider, """{"body":"This send should fail."}""")
            assertEquals(409, denied.statusCode())
            assertEquals("CONVERSATION_CLOSED", json.readTree(denied.body()).path("code").stringValue())
            assertEquals(1, json.readTree(request("GET", messagePath, provider).body()).path("totalItems").asInt())
            assertNull(customerInbox.messages.poll(300, TimeUnit.MILLISECONDS))
            assertNull(providerInbox.messages.poll(300, TimeUnit.MILLISECONDS))
            assertNull(unrelatedInbox.messages.poll(300, TimeUnit.MILLISECONDS))
        } finally {
            sockets.forEach(WebSocket::abort)
        }
    }

    private fun connect(accountId: UUID, inbox: Inbox): WebSocket {
        val socket = http.newWebSocketBuilder()
            .header("Authorization", "Bearer ${access(accountId)}")
            .connectTimeout(Duration.ofSeconds(5))
            .buildAsync(socketUri, inbox).get(5, TimeUnit.SECONDS)
        assertEquals("""{"type":"CHAT_READY"}""", inbox.messages.poll(5, TimeUnit.SECONDS))
        return socket
    }

    private fun request(method: String, path: String, accountId: UUID, body: String? = null): HttpResponse<String> =
        http.send(
            HttpRequest.newBuilder(URI("http://localhost:$port$path"))
                .header("Authorization", "Bearer ${access(accountId)}")
                .header("Content-Type", "application/json")
                .timeout(Duration.ofSeconds(5))
                .method(method, body?.let(HttpRequest.BodyPublishers::ofString) ?: HttpRequest.BodyPublishers.noBody())
                .build(),
            HttpResponse.BodyHandlers.ofString(),
        )

    private fun createConversation(customer: UUID, provider: UUID): UUID {
        val request = UUID.randomUUID()
        val conversation = UUID.randomUUID()
        val plumbing = UUID.fromString("10000000-0000-4000-8000-000000000001")
        jdbc.update("""
            insert into service_requests(id,customer_id,request_type,status,category_id,provider_id,description,general_area,
                exact_location,preferred_date,created_at,updated_at)
            values (?,?,'DIRECT_INVITATION','OPEN',?,?,'Chat test request','Bole','Test address',?,now(),now())
            """.trimIndent(), request, customer, plumbing, provider, LocalDate.now().plusDays(1))
        jdbc.update("""
            insert into conversations(id,request_id,customer_id,provider_id,state,created_at,last_activity_at)
            values (?,?,?,?,'ACTIVE',now(),now())
            """.trimIndent(), conversation, request, customer, provider)
        return conversation
    }

    private fun account(role: AccountRole): UUID {
        val id = UUID.randomUUID()
        jdbc.update("""
            insert into accounts(id,email,password_hash,status,email_verified,phone_verified,credential_version,created_at,updated_at)
            values (?,?,'hash','ACTIVE',true,false,1,now(),now())
            """.trimIndent(), id, "$id@example.test")
        jdbc.update("insert into account_roles(account_id,role) values (?,?)", id, role.name)
        return id
    }

    private fun access(id: UUID) = tokens.issue(accounts.findById(id)!!, UUID.randomUUID(), Instant.now()).value

    private class Inbox : WebSocket.Listener {
        val messages = LinkedBlockingQueue<String>()
        private val fragments = StringBuilder()

        override fun onText(webSocket: WebSocket, data: CharSequence, last: Boolean): java.util.concurrent.CompletionStage<*>? {
            fragments.append(data)
            if (last) {
                messages.add(fragments.toString())
                fragments.clear()
            }
            webSocket.request(1)
            return null
        }
    }

    companion object {
        @Container @ServiceConnection @JvmStatic val postgres = PostgreSQLContainer("postgres:17-alpine")
    }
}
