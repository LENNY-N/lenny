package com.skilledservices.platform.booking

import com.jayway.jsonpath.JsonPath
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
import org.testcontainers.junit.jupiter.Container
import org.testcontainers.junit.jupiter.Testcontainers
import org.testcontainers.postgresql.PostgreSQLContainer
import java.time.*
import java.util.UUID
import kotlin.test.assertEquals

@SpringBootTest
@AutoConfigureMockMvc
@Testcontainers
class BookingLifecyclePostgresIntegrationTest {
    @Autowired lateinit var mockMvc: MockMvc
    @Autowired lateinit var jdbc: JdbcTemplate
    @Autowired lateinit var accounts: AccountStore
    @Autowired lateinit var tokens: AccessTokenPort

    @Test
    fun `provider and customer complete service with idempotent append only history`() {
        val f = fixture(9, 10)
        val unrelatedProvider = provider(f.admin, f.category)
        val unrelatedCustomer = account(AccountRole.CUSTOMER, f.admin, approved = true)

        mockMvc.post("/api/v1/providers/me/bookings/${f.booking}/start") { bearer(access(unrelatedProvider)) }
            .andExpect { status { isForbidden() }; jsonPath("$.code") { value("BOOKING_NOT_OWNED") } }
        mockMvc.post("/api/v1/providers/me/bookings/${f.booking}/start") { bearer(access(f.customer)) }
            .andExpect { status { isForbidden() } }

        start(f).andExpect { status { isOk() }; jsonPath("$.status") { value("IN_PROGRESS") }; jsonPath("$.startedAt") { exists() } }
        start(f).andExpect { status { isOk() }; jsonPath("$.statusHistory.length()") { value(2) } }
        assertEquals(2L, historyCount(f.booking))
        mockMvc.get("/api/v1/providers/me/bookings?current=true") { bearer(access(f.provider)) }
            .andExpect { status { isOk() }; jsonPath("$.items[0].status") { value("IN_PROGRESS") }; jsonPath("$.items[0].title") { exists() } }

        mockMvc.post("/api/v1/providers/me/bookings/${f.booking}/report-complete") { bearer(access(f.provider)) }
            .andExpect { status { isOk() }; jsonPath("$.status") { value("COMPLETION_PENDING") }; jsonPath("$.providerReportedCompleteAt") { exists() } }
        mockMvc.post("/api/v1/customers/me/bookings/${f.booking}/confirm-completion") { bearer(access(unrelatedCustomer)) }
            .andExpect { status { isForbidden() }; jsonPath("$.code") { value("BOOKING_NOT_OWNED") } }
        complete(f).andExpect { status { isOk() }; jsonPath("$.status") { value("COMPLETED") }; jsonPath("$.completedAt") { exists() }; jsonPath("$.statusHistory.length()") { value(4) } }
        complete(f).andExpect { status { isOk() }; jsonPath("$.statusHistory.length()") { value(4) } }
        assertEquals(4L, historyCount(f.booking))
        mockMvc.post("/api/v1/customers/me/bookings/${f.booking}/provider-feedback") {
            bearer(access(f.customer)); contentType = MediaType.APPLICATION_JSON; content = """{"rating":4}"""
        }.andExpect { status { isCreated() } }
        mockMvc.get(recommendationUrl(f)).andExpect {
            status { isOk() }
            jsonPath("$.items[?(@.providerId == '${f.provider}')].recommendation.reliabilityPoints") {
                value(org.hamcrest.Matchers.contains(6.0))
            }
            jsonPath("$.items[?(@.providerId == '${f.provider}')].recommendation.ratingPoints") {
                value(org.hamcrest.Matchers.contains(14.0))
            }
            jsonPath("$.items[?(@.providerId == '${f.provider}')].averageRating") {
                value(org.hamcrest.Matchers.contains(4.0))
            }
            jsonPath("$.items[?(@.providerId == '${f.provider}')].ratingCount") {
                value(org.hamcrest.Matchers.contains(1))
            }
        }

        mockMvc.post("/api/v1/customers/me/bookings/${f.booking}/cancel") {
            bearer(access(f.customer)); contentType = MediaType.APPLICATION_JSON; content = """{"reason":"too late"}"""
        }.andExpect { status { isConflict() }; jsonPath("$.code") { value("BOOKING_INVALID_TRANSITION") } }

        jdbc.update("update marketplace_verifications set status='REJECTED', updated_at=now() where account_id=?", f.provider)
        mockMvc.get("/api/v1/providers/me/bookings?status=COMPLETED&page=0&size=10") { bearer(access(f.provider)) }
            .andExpect { status { isOk() }; jsonPath("$.totalItems") { value(1) }; jsonPath("$.items[0].exactLocation") { value("Lifecycle address 12") } }
        mockMvc.get("/api/v1/providers/me/bookings?current=true") { bearer(access(f.provider)) }
            .andExpect { status { isOk() }; jsonPath("$.totalItems") { value(0) } }
        mockMvc.get("/api/v1/customers/me/bookings?status=COMPLETED&page=0&size=10") { bearer(access(f.customer)) }
            .andExpect { status { isOk() }; jsonPath("$.totalItems") { value(1) } }
        mockMvc.get("/api/v1/providers/me/bookings/${f.booking}") { bearer(access(unrelatedProvider)) }
            .andExpect { status { isForbidden() } }
    }

    @Test
    fun `booking clients can discover and follow actions for their role`() {
        val f = fixture(8, 9)
        val providerPath = "/api/v1/providers/me/bookings/${f.booking}"
        val customerPath = "/api/v1/customers/me/bookings/${f.booking}"

        mockMvc.get("/api/v1/providers/me/bookings?current=true") { bearer(access(f.provider)) }
            .andExpect { jsonPath("$.items[0].availableActions[0].action") { value("START") } }
        mockMvc.get("/api/v1/customers/me/bookings") { bearer(access(f.customer)) }
            .andExpect { jsonPath("$.items[0].availableActions[0].action") { value("CANCEL") } }

        val startPath = actionPath(f.provider, providerPath, "START", "IN_PROGRESS")
        assertEquals("$providerPath/start", startPath)
        val started = mockMvc.post(startPath) { bearer(access(f.provider)) }
            .andExpect {
                status { isOk() }
                jsonPath("$.status") { value("IN_PROGRESS") }
                jsonPath("$.availableActions[0].action") { value("REPORT_COMPLETE") }
            }.andReturn().response.contentAsString
        mockMvc.get(customerPath) { bearer(access(f.customer)) }
            .andExpect { jsonPath("$.availableActions.length()") { value(0) } }

        val reportPath = JsonPath.read<String>(started, "$.availableActions[0].path")
        assertEquals("$providerPath/report-complete", reportPath)
        mockMvc.post(reportPath) { bearer(access(f.provider)) }
            .andExpect {
                status { isOk() }
                jsonPath("$.status") { value("COMPLETION_PENDING") }
                jsonPath("$.availableActions.length()") { value(0) }
            }

        val confirmPath = actionPath(f.customer, customerPath, "CONFIRM_COMPLETION", "COMPLETED")
        assertEquals("$customerPath/confirm-completion", confirmPath)
        mockMvc.post(confirmPath) { bearer(access(f.customer)) }
            .andExpect {
                status { isOk() }
                jsonPath("$.status") { value("COMPLETED") }
                jsonPath("$.availableActions.length()") { value(0) }
            }
    }

    @Test
    fun `advertised cancellation accepts an empty request body`() {
        val f = fixture(15, 16)
        val detailPath = "/api/v1/customers/me/bookings/${f.booking}"
        val path = actionPath(f.customer, detailPath, "CANCEL", "CANCELLED")
        assertEquals("$detailPath/cancel", path)
        repeat(2) {
            mockMvc.post(path) { bearer(access(f.customer)) }.andExpect {
                status { isOk() }
                jsonPath("$.status") { value("CANCELLED") }
                jsonPath("$.availableActions.length()") { value(0) }
            }
        }
        assertEquals(2L, historyCount(f.booking))
    }

    private fun actionPath(account: UUID, path: String, action: String, target: String): String {
        val body = mockMvc.get(path) { bearer(access(account)) }.andExpect {
            status { isOk() }
            jsonPath("$.availableActions.length()") { value(if (action == "START") 2 else 1) }
            jsonPath("$.availableActions[0].action") { value(action) }
            jsonPath("$.availableActions[0].method") { value("POST") }
            jsonPath("$.availableActions[0].targetStatus") { value(target) }
        }.andReturn().response.contentAsString
        return JsonPath.read(body, "$.availableActions[0].path")
    }

    @Test
    fun `customer cancellation retains history and releases the provider interval`() {
        val f = fixture(11, 12)
        discovery(f).andExpect { status { isOk() }; jsonPath("$.totalItems") { value(0) } }
        val window = "&requestedDate=${f.date}&startTime=11:00&endTime=12:00"
        mockMvc.get(recommendationUrl(f) + window).andExpect {
            status { isOk() }; jsonPath("$.totalItems") { value(0) }
        }

        cancel(f).andExpect {
            status { isOk() }; jsonPath("$.status") { value("CANCELLED") }; jsonPath("$.cancelledAt") { exists() }
            jsonPath("$.cancellationReason") { value("Schedule changed") }; jsonPath("$.statusHistory.length()") { value(2) }
        }
        cancel(f).andExpect { status { isOk() }; jsonPath("$.statusHistory.length()") { value(2) } }
        assertEquals(2L, historyCount(f.booking))
        discovery(f).andExpect { status { isOk() }; jsonPath("$.totalItems") { value(1) } }
        mockMvc.get(recommendationUrl(f) + window).andExpect {
            status { isOk() }; jsonPath("$.items[0].recommendation.reliabilityPoints") { value(5.0) }
        }
        mockMvc.get("/api/v1/customers/me/bookings?status=CANCELLED&page=0&size=10") { bearer(access(f.customer)) }
            .andExpect { status { isOk() }; jsonPath("$.totalItems") { value(1) } }
        start(f).andExpect { status { isConflict() }; jsonPath("$.code") { value("BOOKING_INVALID_TRANSITION") } }
    }

    @Test
    fun `invalid lifecycle ordering and cancellation after start are rejected`() {
        val f = fixture(13, 14)
        complete(f).andExpect { status { isConflict() }; jsonPath("$.code") { value("BOOKING_INVALID_TRANSITION") } }
        mockMvc.post("/api/v1/providers/me/bookings/${f.booking}/report-complete") { bearer(access(f.provider)) }
            .andExpect { status { isConflict() }; jsonPath("$.code") { value("BOOKING_INVALID_TRANSITION") } }
        start(f).andExpect { status { isOk() } }
        cancel(f).andExpect { status { isConflict() }; jsonPath("$.code") { value("BOOKING_INVALID_TRANSITION") } }
        assertEquals("IN_PROGRESS", jdbc.queryForObject("select status from bookings where id=?", String::class.java, f.booking))
        assertEquals(2L, historyCount(f.booking))
    }

    @Test
    fun `deleting a customer hides the booking and releases each provider reservation`() {
        val f = fixture(9, 10)
        val bookings = "/api/v1/providers/me/bookings"
        val path = "$bookings/${f.booking}"
        val providerToken = access(f.provider)
        val dates = listOf(f.date, f.date.plusWeeks(1))
        val recurring = f.date.plusWeeks(1).atTime(9, 0).atZone(ADDIS).toOffsetDateTime()
        jdbc.update("insert into booking_sessions (booking_id, scheduled_start, scheduled_end) values (?, ?, ?)",
            f.booking, recurring, recurring.plusHours(1))
        dates.forEach { date ->
            mockMvc.get("/api/v1/providers?categoryId=${f.category}&requestedDate=$date&startTime=09:00&endTime=10:00")
                .andExpect { status { isOk() }; jsonPath("$.totalItems") { value(0) } }
        }
        mockMvc.get(path) { bearer(providerToken) }.andExpect {
            status { isOk() }; jsonPath("$.exactLocation") { value("Lifecycle address 12") }
        }

        deleteAccount(f.customer)
        listOf(bookings, "$bookings?current=true", "$bookings?status=CONFIRMED").forEach { listPath ->
            mockMvc.get(listPath) { bearer(providerToken) }.andExpect {
                status { isOk() }; jsonPath("$.totalItems") { value(0) }
            }
        }
        mockMvc.get(path) { bearer(providerToken) }.andExpect { unavailableBooking() }
        mockMvc.post("$path/start") { bearer(providerToken) }.andExpect { unavailableBooking() }
        mockMvc.post("$path/report-complete") { bearer(providerToken) }.andExpect { unavailableBooking() }
        mockMvc.post("$path/customer-feedback") {
            bearer(providerToken); contentType = MediaType.APPLICATION_JSON; content = """{"rating":5}"""
        }.andExpect { unavailableBooking() }
        dates.forEach { date ->
            mockMvc.get("/api/v1/providers?categoryId=${f.category}&requestedDate=$date&startTime=09:00&endTime=10:00")
                .andExpect { status { isOk() }; jsonPath("$.totalItems") { value(1) } }
        }
        assertEquals(1L, historyCount(f.booking))
    }

    @Test
    fun `deleting a provider hides the booking from the customer and rejects changes or acceptance replay`() {
        val f = fixture(10, 11)
        val bookings = "/api/v1/customers/me/bookings"
        val path = "$bookings/${f.booking}"
        val customerToken = access(f.customer)
        val proposal = jdbc.queryForObject("select proposal_id from bookings where id=?", UUID::class.java, f.booking)
        val start = f.date.atTime(10, 0).atZone(ADDIS).toOffsetDateTime()
        mockMvc.get(bookings) { bearer(customerToken) }.andExpect {
            status { isOk() }; jsonPath("$.totalItems") { value(1) }
        }

        deleteAccount(f.provider)
        listOf(bookings, "$bookings?status=CONFIRMED").forEach { listPath ->
            mockMvc.get(listPath) { bearer(customerToken) }.andExpect {
                status { isOk() }; jsonPath("$.totalItems") { value(0) }
            }
        }
        mockMvc.get(path) { bearer(customerToken) }.andExpect { unavailableBooking() }
        mockMvc.post("$path/cancel") { bearer(customerToken) }.andExpect { unavailableBooking() }
        mockMvc.post("$path/confirm-completion") { bearer(customerToken) }.andExpect { unavailableBooking() }
        mockMvc.post("/api/v1/customers/me/proposals/$proposal/accept") {
            bearer(customerToken); contentType = MediaType.APPLICATION_JSON; content = """{"scheduledStart":"$start"}"""
        }.andExpect { unavailableBooking() }
        val unrelated = account(AccountRole.CUSTOMER, f.admin, approved = true)
        mockMvc.get(path) { bearer(access(unrelated)) }.andExpect { status { isForbidden() } }
        assertEquals(1L, historyCount(f.booking))
    }

    private fun deleteAccount(accountId: UUID) {
        val token = access(accountId)
        mockMvc.delete("/api/v1/me") { bearer(token) }.andExpect { status { isNoContent() } }
        mockMvc.get("/api/v1/me") { bearer(token) }.andExpect { status { isUnauthorized() } }
    }

    private fun org.springframework.test.web.servlet.MockMvcResultMatchersDsl.unavailableBooking() {
        status { isGone() }
        jsonPath("$.code") { value("BOOKING_UNAVAILABLE") }
        jsonPath("$.detail") { value("Booking no longer available") }
    }

    @Test
    fun `rescheduling reserves every new session only after counterpart acceptance and rechecks conflicts`() {
        val f = fixture(9, 10)
        val customerPath = "/api/v1/customers/me/bookings/${f.booking}"
        val providerPath = "/api/v1/providers/me/bookings/${f.booking}"
        val oldStart = f.date.atTime(9, 0).atZone(ADDIS).toOffsetDateTime()
        val newStart = oldStart.plusMinutes(30)
        val oldRecurring = oldStart.plusWeeks(1)
        jdbc.update("insert into booking_sessions(booking_id, scheduled_start, scheduled_end) values (?,?,?)",
            f.booking, oldRecurring, oldRecurring.plusHours(1))
        val proposed = mockMvc.post("$customerPath/reschedule") {
            bearer(access(f.customer)); contentType = MediaType.APPLICATION_JSON
            content = """{"scheduledStart":"$newStart","reason":"Change of plans"}"""
        }.andExpect {
            status { isOk() }
            jsonPath("$.scheduledStart") { value(oldStart.toInstant().toString()) }
            jsonPath("$.canProposeReschedule") { value(false) }
            jsonPath("$.reschedule.status") { value("PENDING") }
            jsonPath("$.reschedule.allowedDecisions[0]") { value("WITHDRAW") }
            jsonPath("$.reschedule.expiresAt") { exists() }
        }.andReturn().response.contentAsString
        val id = JsonPath.read<String>(proposed, "$.reschedule.id")
        mockMvc.get(providerPath) { bearer(access(f.provider)) }.andExpect {
            jsonPath("$.reschedule.allowedDecisions.length()") { value(2) }
            jsonPath("$.reschedule.scheduledEnd") { value(newStart.plusHours(1).toInstant().toString()) }
            jsonPath("$.reschedule.sessions[1].scheduledStart") { value(newStart.plusWeeks(1).toInstant().toString()) }
        }
        respond(customerPath, id, f.customer, "ACCEPT").andExpect { status { isForbidden() } }
        val unrelated = account(AccountRole.SERVICE_PROVIDER, f.admin, approved = true)
        respond(providerPath, id, unrelated, "ACCEPT").andExpect { status { isForbidden() } }

        val other = fixture(11, 12, f)
        jdbc.update("update bookings set scheduled_start=?, scheduled_end=? where id=?",
            newStart.plusWeeks(1), newStart.plusWeeks(1).plusHours(1), other.booking)
        respond(providerPath, id, f.provider, "ACCEPT").andExpect {
            status { isConflict() }; jsonPath("$.code") { value("BOOKING_SCHEDULE_CONFLICT") }
        }
        mockMvc.get(customerPath) { bearer(access(f.customer)) }.andExpect {
            jsonPath("$.scheduledStart") { value(oldStart.toInstant().toString()) }
            jsonPath("$.reschedule.status") { value("PENDING") }
        }
        cancel(other).andExpect { status { isOk() } }
        respond(providerPath, id, f.provider, "ACCEPT").andExpect {
            status { isOk() }
            jsonPath("$.scheduledStart") { value(newStart.toInstant().toString()) }
            jsonPath("$.sessions[1].scheduledStart") { value(newStart.plusWeeks(1).toInstant().toString()) }
            jsonPath("$.reschedule.status") { value("ACCEPTED") }
            jsonPath("$.reschedule.allowedDecisions.length()") { value(0) }
        }
        respond(providerPath, id, f.provider, "ACCEPT").andExpect { status { isOk() } }
        assertEquals(2L, historyCount(f.booking))
        assertEquals(1L, notificationCount(f.customer, f.booking, "BOOKING_RESCHEDULE_ACCEPTED"))
        assertEquals(1L, notificationCount(f.provider, f.booking, "BOOKING_RESCHEDULE_PROPOSED"))
    }

    @Test
    fun `provider cancellation requires a reason notifies the customer and invalidates pending proposals`() {
        val f = fixture(9, 10)
        val path = "/api/v1/providers/me/bookings/${f.booking}"
        val customerPath = "/api/v1/customers/me/bookings/${f.booking}"
        val start = f.date.atTime(11, 0).atZone(ADDIS).toOffsetDateTime()
        val proposed = mockMvc.post("$path/reschedule") {
            bearer(access(f.provider)); contentType = MediaType.APPLICATION_JSON
            content = """{"scheduledStart":"$start"}"""
        }.andExpect { status { isOk() } }.andReturn().response.contentAsString
        val id = JsonPath.read<String>(proposed, "$.reschedule.id")
        respond(customerPath, id, f.customer, "DECLINE").andExpect {
            status { isOk() }; jsonPath("$.reschedule.status") { value("DECLINED") }
        }
        mockMvc.post("$path/reschedule") {
            bearer(access(f.provider)); contentType = MediaType.APPLICATION_JSON
            content = """{"scheduledStart":"$start","reason":"Provider note"}"""
        }.andExpect { status { isOk() } }
        mockMvc.post("$path/cancel") {
            bearer(access(f.provider)); contentType = MediaType.APPLICATION_JSON; content = """{"reason":" "}"""
        }.andExpect { status { isBadRequest() } }
        val unrelated = account(AccountRole.SERVICE_PROVIDER, f.admin, approved = true)
        mockMvc.post("$path/cancel") {
            bearer(access(unrelated)); contentType = MediaType.APPLICATION_JSON; content = """{"reason":"Unavailable"}"""
        }.andExpect { status { isForbidden() } }
        repeat(2) {
            mockMvc.post("$path/cancel") {
                bearer(access(f.provider)); contentType = MediaType.APPLICATION_JSON; content = """{"reason":"Unavailable"}"""
            }.andExpect {
                status { isOk() }
                jsonPath("$.status") { value("CANCELLED") }
                jsonPath("$.cancelledBy") { value("PROVIDER") }
                jsonPath("$.cancellationReason") { value("Unavailable") }
                jsonPath("$.reschedule.status") { value("EXPIRED") }
            }
        }
        mockMvc.get(customerPath) { bearer(access(f.customer)) }.andExpect {
            jsonPath("$.statusHistory[1].actorContext") { value("PROVIDER") }
        }
        assertEquals(1L, notificationCount(f.customer, f.booking, "BOOKING_CANCELLED"))
        discovery(f).andExpect { status { isOk() }; jsonPath("$.totalItems") { value(1) } }
    }

    @Test
    fun `discovery returns reliable booking and invitation statistics with sample sizes`() {
        val f = fixture(9, 10)
        fun providerCard() = mockMvc.get("/api/v1/providers?categoryId=${f.category}")
        providerCard().andExpect {
            status { isOk() }
            jsonPath("$.items[0].reliability.completedBookings") { value(0) }
            jsonPath("$.items[0].reliability.completionRate") { doesNotExist() }
        }
        val completed = listOf(f) + List(3) { fixture(9, 10, f) }
        completed.forEach { booking ->
            start(booking).andExpect { status { isOk() } }
            mockMvc.post("/api/v1/providers/me/bookings/${booking.booking}/report-complete") { bearer(access(f.provider)) }
                .andExpect { status { isOk() } }
            complete(booking).andExpect { status { isOk() } }
        }
        val providerCancelled = fixture(10, 11, f)
        mockMvc.post("/api/v1/providers/me/bookings/${providerCancelled.booking}/cancel") {
            bearer(access(f.provider)); contentType = MediaType.APPLICATION_JSON; content = """{"reason":"Unavailable"}"""
        }.andExpect { status { isOk() } }
        cancel(fixture(11, 12, f)).andExpect { status { isOk() } }

        val sampleStart = Instant.now().minusSeconds(3600).atOffset(ZoneOffset.UTC)
        completed.zip(listOf(60L, 180L, 900L, null)).forEach { (booking, delay) ->
            val invitation = UUID.randomUUID()
            jdbc.update("insert into invitations(id, request_id, provider_id, status, created_at, updated_at) values (?,?,?,'UNAVAILABLE',?,now())",
                invitation, booking.request, f.provider, sampleStart)
            if (delay != null) jdbc.update("""
                insert into marketplace_activity_events(id,aggregate_type,aggregate_id,event_type,actor_id,occurred_at)
                values (?,'INVITATION',?,'INVITATION_ACCEPTED',?,?)
                """.trimIndent(), UUID.randomUUID(), invitation, f.provider, sampleStart.plusSeconds(delay))
        }
        providerCard().andExpect {
            status { isOk() }
            jsonPath("$.items[0].reliability.completedBookings") { value(4) }
            jsonPath("$.items[0].reliability.eligibleConcludedBookings") { value(5) }
            jsonPath("$.items[0].reliability.completionRate") { value(0.8) }
            jsonPath("$.items[0].reliability.invitationResponseSampleSize") { value(3) }
            jsonPath("$.items[0].reliability.typicalInvitationResponseSeconds") { value(180) }
            jsonPath("$.items[0].reliability.invitationResponseWindowDays") { value(90) }
        }
        mockMvc.get("/api/v1/providers/${f.provider}").andExpect {
            jsonPath("$.reliability.completedBookings") { value(4) }
        }
    }

    private fun respond(path: String, id: String, account: UUID, decision: String) =
        mockMvc.post("$path/reschedule/$id/respond") {
            bearer(access(account)); contentType = MediaType.APPLICATION_JSON; content = """{"decision":"$decision"}"""
        }

    private fun notificationCount(recipient: UUID, booking: UUID, type: String) =
        jdbc.queryForObject("select count(*) from notifications where recipient_account_id=? and related_entity_id=? and notification_type=?",
            Long::class.java, recipient, booking, type)

    private data class Fixture(val admin: UUID, val category: UUID, val customer: UUID, val provider: UUID, val booking: UUID,
        val date: LocalDate, val startHour: Int, val endHour: Int, val request: UUID)

    private fun fixture(startHour: Int, endHour: Int, existing: Fixture? = null): Fixture {
        val admin = existing?.admin ?: rawAccount(AccountRole.ADMIN)
        val category = existing?.category ?: UUID.randomUUID()
        if (existing == null) jdbc.update("insert into service_categories(id,name_en,name_am,active,created_at,updated_at) values (?,?,?,true,now(),now())", category, "Lifecycle-$category", "ሙያ")
        val customer = account(AccountRole.CUSTOMER, admin, approved = true)
        val provider = existing?.provider ?: provider(admin, category)
        val request = UUID.randomUUID()
        val proposal = UUID.randomUUID()
        val booking = UUID.randomUUID()
        val date = LocalDate.now(ADDIS).plusDays(8)
        val start = date.atTime(startHour, 0).atZone(ADDIS).toOffsetDateTime()
        val end = date.atTime(endHour, 0).atZone(ADDIS).toOffsetDateTime()
        jdbc.update("insert into service_requests(id,customer_id,request_type,status,category_id,provider_id,description,general_area,exact_location,preferred_date,created_at,updated_at) values (?,?,'JOB_POSTING','PROVIDER_SELECTED',?,?,?,'Bole','Lifecycle address 12',?,now(),now())",
            request, customer, category, provider, "Lifecycle service request with retained private details", date)
        jdbc.update("insert into proposals(id,request_id,provider_id,proposed_price,expected_timeline,provider_message,status,created_at,updated_at) values (?,?,?,950.00,'Two hours','Lifecycle proposal','ACCEPTED',now(),now())", proposal, request, provider)
        jdbc.update("insert into bookings(id,request_id,proposal_id,customer_id,provider_id,scheduled_start,scheduled_end,agreed_price,currency,status,confirmed_at) values (?,?,?,?,?,?,?,950.00,'ETB','CONFIRMED',now())",
            booking, request, proposal, customer, provider, start, end)
        jdbc.update("insert into booking_status_history(id,booking_id,from_status,to_status,actor_account_id,actor_context,occurred_at) values (?,?,null,'CONFIRMED',?,'CUSTOMER',now())", UUID.randomUUID(), booking, customer)
        return Fixture(admin, category, customer, provider, booking, date, startHour, endHour, request)
    }

    private fun provider(admin: UUID, category: UUID): UUID {
        val id = account(AccountRole.SERVICE_PROVIDER, admin, approved = true)
        jdbc.update("insert into provider_profiles(account_id,professional_description,experience_years,service_area,pricing_summary,setup_complete,created_at,updated_at) values (?,?,6,'Addis Ababa','Lifecycle quote',true,now(),now())", id, "Experienced lifecycle integration provider")
        jdbc.update("insert into provider_profile_skills(provider_id,skill) values (?,?)", id, "Lifecycle")
        jdbc.update("insert into provider_service_categories(provider_id,category_id,created_at) values (?,?,now())", id, category)
        jdbc.update("insert into provider_availability(provider_id,available,updated_at) values (?,true,now())", id)
        DayOfWeek.entries.forEach { day ->
            jdbc.update("insert into provider_availability_ranges(id,provider_id,day_of_week,start_time,end_time) values (?,?,?,'08:00','17:00')", UUID.randomUUID(), id, day.name)
        }
        return id
    }

    private fun account(role: AccountRole, admin: UUID, approved: Boolean): UUID {
        val id = rawAccount(role)
        val status = if (approved) "APPROVED" else "PENDING"
        val subject = if (role == AccountRole.CUSTOMER) "CUSTOMER" else "PROVIDER"
        if (approved) jdbc.update("insert into marketplace_verifications(id,account_id,subject_role,status,submitted_at,reviewed_at,reviewer_admin_id,decision_note,created_at,updated_at) values (?,?,?, ?,now(),now(),?,'approved',now(),now())", UUID.randomUUID(), id, subject, status, admin)
        else jdbc.update("insert into marketplace_verifications(id,account_id,subject_role,status,created_at,updated_at) values (?,?,?,'PENDING',now(),now())", UUID.randomUUID(), id, subject)
        return id
    }

    private fun rawAccount(role: AccountRole): UUID {
        val id = UUID.randomUUID()
        val phone = if (role == AccountRole.CUSTOMER) "+251911" + id.toString().filter(Char::isDigit).padEnd(6, '1').take(6) else null
        jdbc.update("insert into accounts(id,email,phone,password_hash,status,email_verified,phone_verified,credential_version,created_at,updated_at) values (?,?,?,'hash','ACTIVE',true,false,1,now(),now())", id, "$role-$id@example.test", phone)
        jdbc.update("insert into account_roles(account_id,role) values (?,?)", id, role.name)
        return id
    }

    private fun start(f: Fixture) = mockMvc.post("/api/v1/providers/me/bookings/${f.booking}/start") { bearer(access(f.provider)) }
    private fun complete(f: Fixture) = mockMvc.post("/api/v1/customers/me/bookings/${f.booking}/confirm-completion") { bearer(access(f.customer)) }
    private fun cancel(f: Fixture) = mockMvc.post("/api/v1/customers/me/bookings/${f.booking}/cancel") {
        bearer(access(f.customer)); contentType = MediaType.APPLICATION_JSON; content = """{"reason":"Schedule changed"}"""
    }
    private fun discovery(f: Fixture) = mockMvc.get("/api/v1/providers?categoryId=${f.category}&requestedDate=${f.date}&startTime=${hour(f.startHour)}:00:00&endTime=${hour(f.endHour)}:00:00")
    private fun recommendationUrl(f: Fixture) = "/api/v1/providers?sort=recommended&categoryId=${f.category}&serviceArea=Bole"
    private fun hour(value: Int) = value.toString().padStart(2, '0')
    private fun historyCount(booking: UUID) = jdbc.queryForObject("select count(*) from booking_status_history where booking_id=?", Long::class.java, booking)!!
    private fun access(id: UUID) = tokens.issue(accounts.findById(id)!!, UUID.randomUUID(), Instant.now()).value
    private fun org.springframework.test.web.servlet.MockHttpServletRequestDsl.bearer(token: String) { header("Authorization", "Bearer $token") }

    companion object {
        private val ADDIS = ZoneId.of("Africa/Addis_Ababa")
        @Container @ServiceConnection @JvmStatic val postgres = PostgreSQLContainer("postgres:17-alpine")
    }
}
