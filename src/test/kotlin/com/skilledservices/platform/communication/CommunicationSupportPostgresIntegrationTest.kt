package com.skilledservices.platform.communication

import com.jayway.jsonpath.JsonPath
import com.skilledservices.platform.communication.infrastructure.persistence.LegacyMessageEncryption
import com.skilledservices.platform.communication.infrastructure.persistence.MessageEncryption
import com.skilledservices.platform.identity.domain.*
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.testcontainers.service.connection.ServiceConnection
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc
import org.springframework.http.MediaType
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.delete
import org.springframework.test.web.servlet.get
import org.springframework.test.web.servlet.post
import org.springframework.test.web.servlet.put
import org.testcontainers.junit.jupiter.Container
import org.testcontainers.junit.jupiter.Testcontainers
import org.testcontainers.postgresql.PostgreSQLContainer
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import javax.crypto.AEADBadTagException

@SpringBootTest
@AutoConfigureMockMvc
@Testcontainers
class CommunicationSupportPostgresIntegrationTest {
    @Autowired lateinit var mockMvc: MockMvc
    @Autowired lateinit var jdbc: JdbcTemplate
    @Autowired lateinit var accounts: AccountStore
    @Autowired lateinit var tokens: AccessTokenPort
    @Autowired lateinit var legacyMessageEncryption: LegacyMessageEncryption
    @Autowired lateinit var messageEncryption: MessageEncryption

    @Test
    fun `legacy messages are backfilled and ciphertext is authenticated to each message`() {
        val fixture = directFixture()
        val response = mockMvc.post("/api/v1/me/conversations") {
            bearer(fixture.provider); json("""{"requestId":"${fixture.request}"}""")
        }.andExpect { status { isCreated() } }.andReturn().response.contentAsString
        val conversationId = UUID.fromString(JsonPath.read(response, "$.id"))
        val messageId = UUID.randomUUID()
        val body = "A message stored before encryption."
        jdbc.update("insert into messages (id, conversation_id, sender_account_id, body, sent_at) values (?, ?, ?, ?, now())",
            messageId, conversationId, fixture.provider, body)
        legacyMessageEncryption.encryptExistingMessages()
        val encrypted = jdbc.queryForObject("select encrypted_body from messages where id=?", ByteArray::class.java, messageId)!!
        assertFalse(encrypted.contentEquals(messageEncryption.encrypt(messageId, conversationId, body)))
        assertFailsWith<AEADBadTagException> { messageEncryption.decrypt(UUID.randomUUID(), conversationId, encrypted) }
        legacyMessageEncryption.encryptExistingMessages()
        assertEquals(body, messageEncryption.decrypt(messageId, conversationId, encrypted))
        assertEquals(null, jdbc.queryForObject("select body from messages where id=?", String::class.java, messageId))
        mockMvc.get("/api/v1/me/conversations/$conversationId/messages") { bearer(fixture.customer) }
            .andExpect { status { isOk() }; jsonPath("$.items[0].body") { value(body) } }
    }

    @Test
    fun `relationship scoped messaging is private paginated readable and blocked without deleting history`() {
        val fixture = directFixture()
        val unrelated = rawAccount(AccountRole.CUSTOMER)
        val created = mockMvc.post("/api/v1/me/conversations") {
            bearer(fixture.customer); json("""{"requestId":"${fixture.request}","counterpartAccountId":"${fixture.provider}"}""")
        }.andExpect {
            status { isCreated() }; jsonPath("$.customerId") { value(fixture.customer.toString()) }
            jsonPath("$.exactLocation") { doesNotExist() }; jsonPath("$.phone") { doesNotExist() }
            jsonPath("$.email") { doesNotExist() }; jsonPath("$.isBlocked") { value(false) }
        }.andReturn().response.contentAsString
        val conversation = UUID.fromString(JsonPath.read(created, "$.id"))

        mockMvc.get("/api/v1/me/conversations/$conversation") { bearer(unrelated) }
            .andExpect { status { isForbidden() }; jsonPath("$.code") { value("CONVERSATION_ACCESS_DENIED") } }
        mockMvc.post("/api/v1/me/conversations/$conversation/messages") {
            bearer(fixture.customer); json("""{"body":"Please bring the standard tools."}""")
        }.andExpect {
            status { isCreated() }; jsonPath("$.body") { value("Please bring the standard tools.") }
            jsonPath("$.exactLocation") { doesNotExist() }; jsonPath("$.phone") { doesNotExist() }
        }
        mockMvc.get("/api/v1/me/conversations/$conversation/messages?page=0&size=10") { bearer(fixture.provider) }
            .andExpect { status { isOk() }; jsonPath("$.totalItems") { value(1) }; jsonPath("$.items[0].readAt") { doesNotExist() } }
        mockMvc.post("/api/v1/me/conversations/$conversation/read") { bearer(fixture.provider) }
            .andExpect { status { isOk() }; jsonPath("$.updatedMessages") { value(1) } }
        mockMvc.get("/api/v1/me/conversations/$conversation/messages?page=0&size=10") { bearer(fixture.customer) }
            .andExpect { status { isOk() }; jsonPath("$.items[0].readAt") { exists() } }

        mockMvc.post("/api/v1/me/blocks") {
            bearer(fixture.provider); json("""{"blockedAccountId":"${fixture.customer}","reasonCategory":"OTHER"}""")
        }.andExpect { status { isCreated() } }
        mockMvc.post("/api/v1/me/blocks") {
            bearer(fixture.provider); json("""{"blockedAccountId":"${fixture.customer}"}""")
        }.andExpect { status { isConflict() }; jsonPath("$.code") { value("BLOCK_ALREADY_EXISTS") } }
        for (participant in listOf(fixture.customer, fixture.provider)) {
            mockMvc.get("/api/v1/me/conversations") { bearer(participant) }.andExpect {
                status { isOk() }; jsonPath("$.items[0].id") { value(conversation.toString()) }
                jsonPath("$.items[0].isBlocked") { value(true) }; jsonPath("$.items[0].state") { value("ACTIVE") }
            }
            mockMvc.get("/api/v1/me/conversations/$conversation") { bearer(participant) }.andExpect {
                status { isOk() }; jsonPath("$.isBlocked") { value(true) }
            }
            mockMvc.get("/api/v1/me/conversations/$conversation/messages") { bearer(participant) }
                .andExpect { status { isOk() }; jsonPath("$.totalItems") { value(1) } }
            mockMvc.post("/api/v1/me/conversations/$conversation/messages") {
                bearer(participant); json("""{"body":"This must be blocked."}""")
            }.andExpect { status { isConflict() }; jsonPath("$.code") { value("INTERACTION_BLOCKED") } }
        }
        mockMvc.post("/api/v1/me/conversations") {
            bearer(fixture.customer); json("""{"requestId":"${fixture.request}"}""")
        }.andExpect { status { isConflict() }; jsonPath("$.code") { value("INTERACTION_BLOCKED") } }
        mockMvc.post("/api/v1/customers/me/requests") {
            bearer(fixture.customer); json("""{"type":"DIRECT_INVITATION","categoryId":"${fixture.category}","providerId":"${fixture.provider}","description":"A second legitimate direct request that blocking must prevent","generalArea":"Bole","exactLocation":"Another private address","preferredDate":"${LocalDate.now().plusDays(5)}"}""")
        }.andExpect { status { isConflict() }; jsonPath("$.code") { value("INTERACTION_BLOCKED") } }
        assertEquals(1L, jdbc.queryForObject("select count(*) from messages where conversation_id=?", Long::class.java, conversation))
        assertEquals(1L, jdbc.queryForObject("select count(*) from service_requests where id=?", Long::class.java, fixture.request))

        mockMvc.delete("/api/v1/me/blocks/${fixture.customer}") { bearer(fixture.provider) }.andExpect { status { isNoContent() } }
        mockMvc.get("/api/v1/me/conversations/$conversation") { bearer(fixture.customer) }
            .andExpect { status { isOk() }; jsonPath("$.isBlocked") { value(false) } }
        mockMvc.post("/api/v1/me/conversations/$conversation/messages") {
            bearer(fixture.customer); json("""{"body":"Communication restored."}""")
        }.andExpect { status { isCreated() } }
    }

    @Test
    fun `pre-booking contact information is rejected and confirmation unlocks the existing chat`() {
        val fixture = directFixture()
        val created = mockMvc.post("/api/v1/me/conversations") {
            bearer(fixture.customer); json("""{"requestId":"${fixture.request}"}""")
        }.andExpect { status { isCreated() } }.andReturn().response.contentAsString
        val conversation = UUID.fromString(JsonPath.read(created, "$.id"))
        val path = "/api/v1/me/conversations/$conversation/messages"
        val contactDetails = listOf(
            "Call me on +251 (91) 123-4567",
            "Call 0911 234 567",
            "Email user+work@example.test",
            "See https://example.com/contact",
            "Open www.example.com",
            "Visit t.me/example",
        )

        for (participant in listOf(fixture.customer, fixture.provider)) {
            for (body in contactDetails) {
                mockMvc.post(path) {
                    bearer(participant); json("""{"body":"$body"}""")
                }.andExpect {
                    status { isEqualTo(422) }
                    content { contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON) }
                    jsonPath("$.code") { value("CONTACT_INFO_NOT_ALLOWED") }
                    jsonPath("$.status") { value(422) }
                    jsonPath("$.requestId") { isNotEmpty() }
                }
            }
        }
        assertEquals(0L, jdbc.queryForObject("select count(*) from messages where conversation_id=?", Long::class.java, conversation))
        assertEquals(0L, jdbc.queryForObject("select count(*) from notifications where related_entity_id=?", Long::class.java, conversation))
        mockMvc.post(path) {
            bearer(fixture.customer); json("""{"body":"Please bring a 10 mm wrench on 2026-12-07 at 12:30."}""")
        }.andExpect { status { isCreated() } }

        bookingFixture(fixture)
        for (body in contactDetails) {
            mockMvc.post(path) {
                bearer(fixture.provider); json("""{"body":"$body"}""")
            }.andExpect { status { isCreated() }; jsonPath("$.body") { value(body) } }
        }
    }

    @Test
    fun `opening a conversation requires a marketplace relationship`() {
        val unrelated = rawAccount(AccountRole.CUSTOMER)
        val fixture = directFixture()
        mockMvc.post("/api/v1/me/conversations") {
            bearer(unrelated); json("""{"requestId":"${fixture.request}"}""")
        }.andExpect {
            status { isBadRequest() }; jsonPath("$.code") { value("CONVERSATION_RELATIONSHIP_REQUIRED") }
        }
    }

    @Test
    fun `booking dispute atomically enters review prevents duplicates and supports admin resolution`() {
        val fixture = bookingFixture()
        val unrelated = rawAccount(AccountRole.CUSTOMER)
        mockMvc.post("/api/v1/me/support-cases") {
            bearer(unrelated); json("""{"bookingId":"${fixture.booking}","type":"BOOKING_DISPUTE","description":"Not my Booking"}""")
        }.andExpect { status { isForbidden() }; jsonPath("$.code") { value("SUPPORT_CASE_ACCESS_DENIED") } }

        val created = mockMvc.post("/api/v1/me/support-cases") {
            bearer(fixture.customer); json("""{"bookingId":"${fixture.booking}","type":"BOOKING_DISPUTE","description":"The completed work needs support review."}""")
        }.andExpect {
            status { isCreated() }; jsonPath("$.status") { value("OPEN") }; jsonPath("$.internalNote") { doesNotExist() }
        }.andReturn().response.contentAsString
        val caseId = UUID.fromString(JsonPath.read(created, "$.id"))
        assertEquals("UNDER_REVIEW", jdbc.queryForObject("select status from bookings where id=?", String::class.java, fixture.booking))
        assertEquals(2L, jdbc.queryForObject("select count(*) from booking_status_history where booking_id=?", Long::class.java, fixture.booking))

        mockMvc.post("/api/v1/me/support-cases") {
            bearer(fixture.provider); json("""{"bookingId":"${fixture.booking}","type":"BOOKING_DISPUTE","description":"Duplicate active dispute"}""")
        }.andExpect { status { isConflict() }; jsonPath("$.code") { value("ACTIVE_DISPUTE_EXISTS") } }
        mockMvc.get("/api/v1/admin/support-cases") { bearer(fixture.customer) }.andExpect { status { isForbidden() } }
        mockMvc.post("/api/v1/admin/support-cases/$caseId/review") {
            bearer(fixture.admin); json("""{"status":"IN_REVIEW","internalNote":"Admin-only investigation note"}""")
        }.andExpect { status { isOk() }; jsonPath("$.status") { value("IN_REVIEW") }; jsonPath("$.internalNote") { value("Admin-only investigation note") } }
        mockMvc.post("/api/v1/admin/support-cases/$caseId/review") {
            bearer(fixture.admin); json("""{"status":"RESOLVED","internalNote":"Evidence reviewed","resolutionOutcome":"Case reviewed; no financial action exists in this platform."}""")
        }.andExpect { status { isOk() }; jsonPath("$.status") { value("RESOLVED") }; jsonPath("$.resolvedAt") { exists() } }
        mockMvc.get("/api/v1/me/support-cases/$caseId") { bearer(fixture.provider) }
            .andExpect { status { isOk() }; jsonPath("$.internalNote") { doesNotExist() }; jsonPath("$.resolutionOutcome") { exists() } }
        assertEquals("CONFIRMED", bookingStatus(fixture))
        mockMvc.get("/api/v1/customers/me/bookings/${fixture.booking}") { bearer(fixture.customer) }.andExpect {
            status { isOk() }; jsonPath("$.availableActions[0].action") { value("CANCEL") }
        }
        resolveCase(fixture, caseId)
        assertEquals(3L, bookingHistoryCount(fixture))
        assertEquals(2L, reviewResolutionNotifications(fixture))
        mockMvc.post("/api/v1/customers/me/bookings/${fixture.booking}/cancel") {
            bearer(fixture.customer); json("""{"reason":"Plans changed after the review"}""")
        }.andExpect { status { isOk() }; jsonPath("$.status") { value("CANCELLED") } }
    }

    @Test
    fun `admin resolution restores each service stage and preserves completed booking timestamps`() {
        for (original in listOf("IN_PROGRESS", "COMPLETION_PENDING", "COMPLETED")) {
            val f = bookingFixture()
            mockMvc.post("/api/v1/providers/me/bookings/${f.booking}/start") { bearer(f.provider) }.andExpect { status { isOk() } }
            if (original != "IN_PROGRESS") {
                mockMvc.post("/api/v1/providers/me/bookings/${f.booking}/report-complete") { bearer(f.provider) }.andExpect { status { isOk() } }
            }
            if (original == "COMPLETED") {
                mockMvc.post("/api/v1/customers/me/bookings/${f.booking}/confirm-completion") { bearer(f.customer) }.andExpect { status { isOk() } }
            }
            val completedAt = jdbc.queryForObject("select completed_at::text from bookings where id=?", String::class.java, f.booking)
            val caseId = openDispute(f, f.provider)
            mockMvc.get("/api/v1/customers/me/bookings/${f.booking}") { bearer(f.customer) }.andExpect {
                jsonPath("$.status") { value("UNDER_REVIEW") }; jsonPath("$.availableActions.length()") { value(0) }
            }
            mockMvc.post("/api/v1/customers/me/bookings/${f.booking}/cancel") { bearer(f.customer); json("{}") }.andExpect { status { isConflict() } }
            mockMvc.post("/api/v1/admin/support-cases/$caseId/review") {
                bearer(f.customer); json("""{"status":"RESOLVED","resolutionOutcome":"Not an admin"}""")
            }.andExpect { status { isForbidden() } }
            resolveCase(f, caseId)
            assertEquals(original, bookingStatus(f))
            assertEquals(completedAt, jdbc.queryForObject("select completed_at::text from bookings where id=?", String::class.java, f.booking))
            mockMvc.get("/api/v1/customers/me/bookings/${f.booking}") { bearer(f.customer) }.andExpect {
                status { isOk() }; jsonPath("$.status") { value(original) }
                jsonPath("$.availableActions.length()") { value(if (original == "COMPLETION_PENDING") 1 else 0) }
            }
            mockMvc.get("/api/v1/providers/me/bookings/${f.booking}") { bearer(f.provider) }.andExpect {
                status { isOk() }; jsonPath("$.status") { value(original) }
                jsonPath("$.availableActions.length()") { value(if (original == "IN_PROGRESS") 1 else 0) }
            }
            if (original == "COMPLETED") {
                mockMvc.post("/api/v1/customers/me/bookings/${f.booking}/cancel") { bearer(f.customer); json("{}") }
                    .andExpect { status { isConflict() }; jsonPath("$.code") { value("BOOKING_INVALID_TRANSITION") } }
            }
        }
    }

    @Test
    fun `repeating a terminal admin review repairs legacy stuck bookings exactly once`() {
        for (terminal in listOf("RESOLVED", "CLOSED")) {
            val f = bookingFixture()
            val caseId = openDispute(f)
            // Reproduce the old release: case resolved, booking left UNDER_REVIEW.
            jdbc.update("update support_cases set status=?,resolution_outcome='Legacy admin resolution',resolved_at=now() where id=?", terminal, caseId)
            val resolvedAt = jdbc.queryForObject("select resolved_at::text from support_cases where id=?", String::class.java, caseId)
            mockMvc.post("/api/v1/admin/support-cases/$caseId/review") {
                bearer(f.admin); json("""{"status":"$terminal"}""")
            }.andExpect { status { isOk() }; jsonPath("$.resolutionOutcome") { value("Legacy admin resolution") } }
            resolveCase(f, caseId, terminal)
            assertEquals("CONFIRMED", bookingStatus(f))
            assertEquals(3L, bookingHistoryCount(f))
            assertEquals(2L, reviewResolutionNotifications(f))
            assertEquals(resolvedAt, jdbc.queryForObject("select resolved_at::text from support_cases where id=?", String::class.java, caseId))
        }
    }

    @Test
    fun `reviewing an older resolved case cannot clear a newer active dispute`() {
        val f = bookingFixture()
        val first = openDispute(f)
        resolveCase(f, first)
        val second = openDispute(f, f.provider)
        resolveCase(f, first)
        resolveCase(f, first, "CLOSED")
        assertEquals("UNDER_REVIEW", bookingStatus(f))
        assertEquals("OPEN", jdbc.queryForObject("select status from support_cases where id=?", String::class.java, second))
        resolveCase(f, second)
        assertEquals("CONFIRMED", bookingStatus(f))
        assertEquals(5L, bookingHistoryCount(f))
        assertEquals(4L, reviewResolutionNotifications(f))
    }

    @Test
    fun `missing review history rolls back case resolution instead of guessing a booking status`() {
        val f = bookingFixture()
        val caseId = openDispute(f)
        jdbc.update("delete from booking_status_history where booking_id=?", f.booking)
        mockMvc.post("/api/v1/admin/support-cases/$caseId/review") {
            bearer(f.admin); json("""{"status":"RESOLVED","resolutionOutcome":"Reviewed"}""")
        }.andExpect { status { isConflict() }; jsonPath("$.code") { value("BOOKING_REVIEW_HISTORY_INVALID") } }
        assertEquals("UNDER_REVIEW", bookingStatus(f))
        assertEquals("OPEN", jdbc.queryForObject("select status from support_cases where id=?", String::class.java, caseId))
        assertEquals(0L, reviewResolutionNotifications(f))
    }

    @Test
    fun `concurrent admin resolution is idempotent and notifies each participant once`() {
        val f = bookingFixture()
        val caseId = openDispute(f)
        val start = CountDownLatch(1)
        val pool = Executors.newFixedThreadPool(2)
        try {
            val results = List(2) {
                pool.submit<Int> {
                    start.await()
                    mockMvc.post("/api/v1/admin/support-cases/$caseId/review") {
                        bearer(f.admin); json("""{"status":"RESOLVED","resolutionOutcome":"Reviewed"}""")
                    }.andReturn().response.status
                }
            }
            start.countDown()
            assertEquals(listOf(200, 200), results.map { it.get(20, TimeUnit.SECONDS) })
        } finally { pool.shutdownNow() }
        assertEquals("CONFIRMED", bookingStatus(f))
        assertEquals(3L, bookingHistoryCount(f))
        assertEquals(2L, reviewResolutionNotifications(f))
    }

    @Test
    fun `resolving support cannot revive a booking with a deleted participant`() {
        val f = bookingFixture()
        val caseId = openDispute(f)
        mockMvc.delete("/api/v1/me") { bearer(f.provider) }.andExpect { status { isNoContent() } }
        val before = bookingStatus(f)
        val historyBefore = bookingHistoryCount(f)
        resolveCase(f, caseId)
        assertEquals(before, bookingStatus(f))
        assertEquals(historyBefore, bookingHistoryCount(f))
        assertEquals(0L, reviewResolutionNotifications(f))
        mockMvc.get("/api/v1/customers/me/bookings/${f.booking}") { bearer(f.customer) }.andExpect {
            status { isGone() }; jsonPath("$.code") { value("BOOKING_UNAVAILABLE") }
        }
    }

    private fun openDispute(f: Fixture, actor: UUID = f.customer): UUID {
        val response = mockMvc.post("/api/v1/me/support-cases") {
            bearer(actor); json("""{"bookingId":"${f.booking}","type":"BOOKING_DISPUTE","description":"Please review this booking"}""")
        }.andExpect { status { isCreated() } }.andReturn().response.contentAsString
        return UUID.fromString(JsonPath.read(response, "$.id"))
    }

    @Test
    fun `ordinary support resolution does not change booking status`() {
        val f = bookingFixture()
        val response = mockMvc.post("/api/v1/me/support-cases") {
            bearer(f.customer); json("""{"bookingId":"${f.booking}","type":"SUPPORT","description":"A general support question"}""")
        }.andExpect { status { isCreated() } }.andReturn().response.contentAsString
        resolveCase(f, UUID.fromString(JsonPath.read(response, "$.id")))
        assertEquals("CONFIRMED", bookingStatus(f))
        assertEquals(1L, bookingHistoryCount(f))
        assertEquals(0L, reviewResolutionNotifications(f))
    }

    private fun resolveCase(f: Fixture, id: UUID, status: String = "RESOLVED") {
        mockMvc.post("/api/v1/admin/support-cases/$id/review") {
            bearer(f.admin); json("""{"status":"$status","resolutionOutcome":"Administrator reviewed the evidence"}""")
        }.andExpect { status { isOk() }; jsonPath("$.status") { value(status) } }
    }

    private fun bookingStatus(f: Fixture) = jdbc.queryForObject("select status from bookings where id=?", String::class.java, f.booking)
    private fun bookingHistoryCount(f: Fixture) = jdbc.queryForObject("select count(*) from booking_status_history where booking_id=?", Long::class.java, f.booking)
    private fun reviewResolutionNotifications(f: Fixture) = jdbc.queryForObject("select count(*) from notifications where related_entity_id=? and notification_type='BOOKING_REVIEW_RESOLVED'", Long::class.java, f.booking)

    @Test
    fun `reports moderation notifications and AM EN preferences remain account scoped`() {
        val fixture = directFixture()
        val report = mockMvc.post("/api/v1/me/reports") {
            bearer(fixture.customer); json("""{"reportedAccountId":"${fixture.provider}","relatedEntityType":"REQUEST","relatedEntityId":"${fixture.request}","category":"OTHER","description":"Please review this marketplace interaction."}""")
        }.andExpect { status { isCreated() }; jsonPath("$.status") { value("OPEN") } }
            .andReturn().response.contentAsString
        val reportId = UUID.fromString(JsonPath.read(report, "$.id"))

        mockMvc.get("/api/v1/admin/reports/$reportId") { bearer(fixture.provider) }
            .andExpect { status { isForbidden() } }
        mockMvc.get("/api/v1/admin/reports/$reportId") { bearer(fixture.admin) }.andExpect {
            status { isOk() }; jsonPath("$.status") { value("OPEN") }
        }
        mockMvc.post("/api/v1/admin/reports/$reportId/review") {
            bearer(fixture.admin); json("""{"status":"IN_REVIEW"}""")
        }.andExpect {
            status { isOk() }; jsonPath("$.status") { value("IN_REVIEW") }
        }
        assertEquals(1L, jdbc.queryForObject(
            "select count(*) from platform_audit_events where event_type='USER_REPORT_REVIEW_STARTED' and actor_account_id=?",
            Long::class.java, fixture.admin,
        ))
        mockMvc.post("/api/v1/admin/reports/$reportId/review") {
            bearer(fixture.customer); json("""{"status":"RESOLVED","moderationNote":"No"}""")
        }.andExpect { status { isForbidden() } }
        mockMvc.post("/api/v1/admin/reports/$reportId/review") {
            bearer(fixture.admin); json("""{"status":"RESOLVED","moderationNote":"Reviewed against platform policy."}""")
        }.andExpect {
            status { isOk() }; jsonPath("$.status") { value("RESOLVED") }
            jsonPath("$.reviewedBy") { value(fixture.admin.toString()) }
        }
        mockMvc.get("/api/v1/me/reports") { bearer(fixture.customer) }.andExpect {
            status { isOk() }; jsonPath("$.items[0].status") { value("RESOLVED") }
            jsonPath("$.items[0].reviewedBy") { doesNotExist() }
        }
        mockMvc.get("/api/v1/me/notifications?unreadOnly=true&page=0&size=20") { bearer(fixture.customer) }
            .andExpect { status { isOk() }; jsonPath("$.items[0].type") { value("REPORT_REVIEWED") }; jsonPath("$.items[0].description") { doesNotExist() } }
        mockMvc.get("/api/v1/me/notifications") { bearer(fixture.provider) }
            .andExpect { status { isOk() }; jsonPath("$.items[?(@.type == 'REPORT_REVIEWED')]") { isEmpty() } }

        mockMvc.put("/api/v1/me/preferences") {
            bearer(fixture.customer); json("""{"preferredLanguage":"AM","marketplaceNotificationsEnabled":false,"communicationNotificationsEnabled":true,"supportNotificationsEnabled":true}""")
        }.andExpect { status { isOk() }; jsonPath("$.preferredLanguage") { value("AM") }; jsonPath("$.marketplaceNotificationsEnabled") { value(false) } }
        mockMvc.get("/api/v1/me/preferences") { bearer(fixture.provider) }
            .andExpect { status { isOk() }; jsonPath("$.preferredLanguage") { value("EN") } }
    }

    @Test
    fun `either direction of blocking makes invitation cards unavailable and denies booking selection`() {
        for (providerBlocks in listOf(false, true)) {
            val f = directFixture()
            val invitation = jdbc.queryForObject("select id from invitations where request_id=?", UUID::class.java, f.request)!!
            val proposal = UUID.randomUUID()
            jdbc.update("insert into proposals(id,request_id,provider_id,proposed_price,expected_timeline,provider_message,status,created_at,updated_at) values (?,?,?,500.00,'One day','Existing pending proposal','PENDING',now(),now())",
                proposal, f.request, f.provider)
            val blocker = if (providerBlocks) f.provider else f.customer
            val blocked = if (providerBlocks) f.customer else f.provider
            mockMvc.post("/api/v1/me/blocks") {
                bearer(blocker); json("""{"blockedAccountId":"$blocked"}""")
            }.andExpect { status { isCreated() } }

            for (account in listOf(f.customer, f.provider)) {
                mockMvc.get("/api/v1/me/notifications") { bearer(account) }.andExpect {
                    status { isOk() }
                    jsonPath("$.items[?(@.type == 'MARKETPLACE_AVAILABILITY_CHANGED')]") { isNotEmpty() }
                }
            }
            mockMvc.get("/api/v1/providers/me/invitations/$invitation") { bearer(f.provider) }.andExpect {
                status { isOk() }
                jsonPath("$.isBlocked") { value(true) }
                jsonPath("$.invitationStatus") { value("UNAVAILABLE") }
            }
            mockMvc.get("/api/v1/providers/me/invitations") { bearer(f.provider) }.andExpect {
                status { isOk() }
                jsonPath("$.items[?(@.invitationId == '$invitation')].invitationStatus") {
                    value(org.hamcrest.Matchers.contains("UNAVAILABLE"))
                }
            }
            mockMvc.get("/api/v1/customers/me/requests/${f.request}") { bearer(f.customer) }.andExpect {
                status { isOk() }
                jsonPath("$.isBlocked") { value(true) }
                jsonPath("$.invitationStatus") { value("UNAVAILABLE") }
            }
            mockMvc.get("/api/v1/customers/me/proposals/$proposal") { bearer(f.customer) }.andExpect {
                status { isOk() }; jsonPath("$.isBlocked") { value(true) }
            }
            mockMvc.post("/api/v1/providers/me/invitations/$invitation/accept") { bearer(f.provider) }.andExpect {
                status { isConflict() }; jsonPath("$.code") { value("INTERACTION_BLOCKED") }
            }
            mockMvc.post("/api/v1/customers/me/proposals/$proposal/accept") {
                bearer(f.customer); json("""{"scheduledStart":"${Instant.now().plusSeconds(86_400).atOffset(ZoneOffset.UTC)}"}""")
            }.andExpect { status { isConflict() }; jsonPath("$.code") { value("INTERACTION_BLOCKED") } }
            assertEquals(0, jdbc.queryForObject("select count(*) from bookings where request_id=?", Int::class.java, f.request))

            mockMvc.delete("/api/v1/me/blocks/$blocked") { bearer(blocker) }.andExpect { status { isNoContent() } }
            mockMvc.get("/api/v1/providers/me/invitations/$invitation") { bearer(f.provider) }.andExpect {
                status { isOk() }
                jsonPath("$.isBlocked") { value(false) }
                jsonPath("$.invitationStatus") { value("PENDING") }
            }

            jdbc.update("update service_requests set request_type='JOB_POSTING',provider_id=null where id=?", f.request)
            jdbc.update("update provider_profiles set service_area='All Addis Ababa' where account_id=?", f.provider)
            mockMvc.get("/api/v1/providers/me/jobs") { bearer(f.provider) }.andExpect {
                status { isOk() }
                jsonPath("$.items[?(@.requestId == '${f.request}')]") { isNotEmpty() }
            }
            mockMvc.post("/api/v1/me/blocks") {
                bearer(blocker); json("""{"blockedAccountId":"$blocked"}""")
            }.andExpect { status { isCreated() } }
            mockMvc.get("/api/v1/providers/me/jobs") { bearer(f.provider) }.andExpect {
                status { isOk() }
                jsonPath("$.items[?(@.requestId == '${f.request}')]") { isEmpty() }
            }
        }
    }

    @Test
    fun `both booking participants can privately report and block each other`() {
        val fixture = bookingFixture()
        val unrelated = rawAccount(AccountRole.CUSTOMER)
        val pairs = listOf(fixture.customer to fixture.provider, fixture.provider to fixture.customer)
        val bookingId = checkNotNull(fixture.booking)
        val created = mockMvc.post("/api/v1/me/conversations") {
            bearer(fixture.customer); json("""{"bookingId":"$bookingId"}""")
        }.andExpect { status { isCreated() } }.andReturn().response.contentAsString
        val conversationId = JsonPath.read<String>(created, "$.id")

        pairs.forEach { (actor, counterpart) ->
            mockMvc.post("/api/v1/me/reports") {
                bearer(actor)
                json("""{"reportedAccountId":"$counterpart","relatedEntityType":"BOOKING","relatedEntityId":"$bookingId","category":"SAFETY","description":"Please review this booking interaction."}""")
            }.andExpect {
                status { isCreated() }
                jsonPath("$.status") { value("OPEN") }
                jsonPath("$.relatedEntityId") { value(bookingId.toString()) }
            }
            mockMvc.post("/api/v1/me/blocks") {
                bearer(actor); json("""{"blockedAccountId":"$counterpart","reasonCategory":"SAFETY"}""")
            }.andExpect { status { isCreated() } }
        }
        for ((role, account) in listOf("customers" to fixture.customer, "providers" to fixture.provider)) {
            mockMvc.get("/api/v1/$role/me/bookings/$bookingId") { bearer(account) }.andExpect {
                status { isOk() }
                jsonPath("$.isBlocked") { value(true) }
                jsonPath("$.status") { value("CONFIRMED") }
            }
        }
        pairs.forEach { (actor, counterpart) ->
            mockMvc.get("/api/v1/me/reports") { bearer(actor) }.andExpect {
                status { isOk() }
                jsonPath("$.totalItems") { value(1) }
                jsonPath("$.items[0].reporterAccountId") { value(actor.toString()) }
            }
            mockMvc.get("/api/v1/me/blocks") { bearer(actor) }.andExpect {
                status { isOk() }
                jsonPath("$.length()") { value(1) }
                jsonPath("$[0].blockedAccountId") { value(counterpart.toString()) }
            }
        }
        mockMvc.post("/api/v1/me/blocks") {
            bearer(unrelated); json("""{"blockedAccountId":"${fixture.provider}"}""")
        }.andExpect { jsonPath("$.code") { value("BLOCK_RELATIONSHIP_REQUIRED") } }
        mockMvc.post("/api/v1/me/reports") {
            bearer(unrelated)
            json("""{"reportedAccountId":"${fixture.provider}","relatedEntityType":"BOOKING","relatedEntityId":"$bookingId","category":"SAFETY","description":"Unrelated attempt."}""")
        }.andExpect { jsonPath("$.code") { value("REPORT_CONTEXT_INVALID") } }

        mockMvc.delete("/api/v1/me/blocks/${fixture.provider}") { bearer(fixture.customer) }
            .andExpect { status { isNoContent() } }
        mockMvc.get("/api/v1/customers/me/bookings/$bookingId") { bearer(fixture.customer) }.andExpect {
            status { isOk() }; jsonPath("$.isBlocked") { value(true) }
        }
        mockMvc.post("/api/v1/me/conversations/$conversationId/messages") {
            bearer(fixture.provider); json("""{"body":"The other block is still in force."}""")
        }.andExpect { status { isConflict() }; jsonPath("$.code") { value("INTERACTION_BLOCKED") } }

        mockMvc.delete("/api/v1/me/blocks/${fixture.customer}") { bearer(fixture.provider) }
            .andExpect { status { isNoContent() } }
        mockMvc.get("/api/v1/customers/me/bookings/$bookingId") { bearer(fixture.customer) }.andExpect {
            status { isOk() }; jsonPath("$.isBlocked") { value(false) }
        }
        mockMvc.post("/api/v1/me/conversations/$conversationId/messages") {
            bearer(fixture.provider); json("""{"body":"Messaging is available again."}""")
        }.andExpect { status { isCreated() } }
        assertEquals("CONFIRMED", jdbc.queryForObject("select status from bookings where id=?", String::class.java, bookingId))
    }

    @Test
    fun `a provider can report a shared job but cannot share contact information after another provider is booked`() {
        val fixture = bookingFixture()
        val previousBidder = rawAccount(AccountRole.SERVICE_PROVIDER)
        jdbc.update("update service_requests set request_type='JOB_POSTING' where id=?", fixture.request)
        val previousProposal = UUID.randomUUID()
        jdbc.update("""
            insert into proposals(id,request_id,provider_id,proposed_price,expected_timeline,provider_message,status,created_at,updated_at,rejected_at)
            values (?,?,?,500.00,'One day','Previous proposal','REJECTED',now(),now(),now())
            """.trimIndent(), previousProposal, fixture.request, previousBidder)
        val created = mockMvc.post("/api/v1/me/conversations") {
            bearer(previousBidder); json("""{"proposalId":"$previousProposal"}""")
        }.andExpect { status { isCreated() } }.andReturn().response.contentAsString
        val conversation = UUID.fromString(JsonPath.read(created, "$.id"))
        mockMvc.post("/api/v1/me/conversations/$conversation/messages") {
            bearer(previousBidder); json("""{"body":"Email me at previous@example.test"}""")
        }.andExpect {
            status { isEqualTo(422) }; jsonPath("$.code") { value("CONTACT_INFO_NOT_ALLOWED") }
        }

        mockMvc.post("/api/v1/me/reports") {
            bearer(previousBidder)
            json("""{"reportedAccountId":"${fixture.customer}","relatedEntityType":"REQUEST","relatedEntityId":"${fixture.request}","category":"SAFETY","description":"Please review this job interaction."}""")
        }.andExpect { status { isCreated() } }
    }

    private data class Fixture(val admin: UUID, val customer: UUID, val provider: UUID, val request: UUID,
        val category: UUID, val booking: UUID? = null)

    private fun directFixture(): Fixture {
        val admin = rawAccount(AccountRole.ADMIN)
        val customer = rawAccount(AccountRole.CUSTOMER)
        val provider = rawAccount(AccountRole.SERVICE_PROVIDER)
        val category = category()
        approve(customer, "CUSTOMER", admin)
        approve(provider, "PROVIDER", admin)
        jdbc.update("insert into provider_profiles(account_id,professional_description,experience_years,service_area,pricing_summary,setup_complete,created_at,updated_at) values (?,'Communication provider',3,'Addis Ababa','Quote',true,now(),now())", provider)
        jdbc.update("insert into provider_service_categories(provider_id,category_id,created_at) values (?,?,now())", provider, category)
        val request = UUID.randomUUID()
        jdbc.update("""insert into service_requests(id,customer_id,request_type,status,category_id,provider_id,description,general_area,exact_location,preferred_date,created_at,updated_at)
            values (?,?,'DIRECT_INVITATION','OPEN',?,?,?,'Bole','Private house location',?,now(),now())""".trimIndent(),
            request, customer, category, provider, "Relationship-backed communication request", LocalDate.now().plusDays(3))
        jdbc.update("insert into invitations(id,request_id,provider_id,status,created_at,updated_at) values (?,?,?,'PENDING',now(),now())", UUID.randomUUID(), request, provider)
        return Fixture(admin, customer, provider, request, category)
    }

    private fun bookingFixture(base: Fixture = directFixture()): Fixture {
        val proposal = UUID.randomUUID()
        val booking = UUID.randomUUID()
        jdbc.update("update invitations set status='ACCEPTED' where request_id=?", base.request)
        jdbc.update("update service_requests set status='PROVIDER_SELECTED' where id=?", base.request)
        jdbc.update("insert into proposals(id,request_id,provider_id,proposed_price,expected_timeline,provider_message,status,created_at,updated_at) values (?,?,?,500.00,'One day','Dispute fixture proposal','ACCEPTED',now(),now())", proposal, base.request, base.provider)
        val start = Instant.now().plusSeconds(86_400).atOffset(ZoneOffset.UTC)
        jdbc.update("insert into bookings(id,request_id,proposal_id,customer_id,provider_id,scheduled_start,scheduled_end,agreed_price,currency,status,confirmed_at) values (?,?,?,?,?,?,?,500.00,'ETB','CONFIRMED',now())",
            booking, base.request, proposal, base.customer, base.provider, start, start.plusSeconds(3600))
        jdbc.update("insert into booking_status_history(id,booking_id,from_status,to_status,actor_account_id,actor_context,occurred_at) values (?,?,null,'CONFIRMED',?,'CUSTOMER',now())", UUID.randomUUID(), booking, base.customer)
        return base.copy(booking = booking)
    }

    private fun category(): UUID = UUID.randomUUID().also {
        jdbc.update("insert into service_categories(id,name_en,name_am,active,created_at,updated_at) values (?,?,?,true,now(),now())", it, "Communication-$it", "አገልግሎት")
    }

    private fun approve(accountId: UUID, subject: String, adminId: UUID) {
        jdbc.update("insert into marketplace_verifications(id,account_id,subject_role,status,submitted_at,reviewed_at,reviewer_admin_id,decision_note,created_at,updated_at) values (?, ?, ?, 'APPROVED',now(),now(),?,'approved',now(),now())",
            UUID.randomUUID(), accountId, subject, adminId)
    }

    private fun rawAccount(role: AccountRole): UUID {
        val id = UUID.randomUUID()
        jdbc.update("insert into accounts(id,email,password_hash,status,email_verified,phone_verified,credential_version,created_at,updated_at) values (?,?,'hash','ACTIVE',true,false,1,now(),now())", id, "$role-$id@example.test")
        jdbc.update("insert into account_roles(account_id,role) values (?,?)", id, role.name)
        return id
    }

    private fun access(id: UUID) = tokens.issue(accounts.findById(id)!!, UUID.randomUUID(), Instant.now()).value
    private fun org.springframework.test.web.servlet.MockHttpServletRequestDsl.bearer(id: UUID) { header("Authorization", "Bearer ${access(id)}") }
    private fun org.springframework.test.web.servlet.MockHttpServletRequestDsl.json(value: String) { contentType = MediaType.APPLICATION_JSON; content = value }

    companion object {
        @Container @ServiceConnection @JvmStatic val postgres = PostgreSQLContainer("postgres:17-alpine")
    }
}
