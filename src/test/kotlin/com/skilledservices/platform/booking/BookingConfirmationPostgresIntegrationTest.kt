package com.skilledservices.platform.booking

import com.jayway.jsonpath.JsonPath
import com.skilledservices.platform.booking.application.BookingService
import com.skilledservices.platform.booking.application.ConfirmBookingCommand
import com.skilledservices.platform.booking.domain.*
import com.skilledservices.platform.identity.domain.*
import com.skilledservices.platform.requests.domain.ProviderNotEligibleException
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
import org.springframework.test.web.servlet.multipart
import org.springframework.test.web.servlet.post
import org.springframework.mock.web.MockMultipartFile
import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import org.testcontainers.junit.jupiter.Container
import org.testcontainers.junit.jupiter.Testcontainers
import org.testcontainers.postgresql.PostgreSQLContainer
import java.math.BigDecimal
import java.time.*
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicLong
import javax.imageio.ImageIO
import kotlin.test.*

@SpringBootTest
@AutoConfigureMockMvc
@Testcontainers
class BookingConfirmationPostgresIntegrationTest {
    @Autowired lateinit var bookingService: BookingService
    @Autowired lateinit var mockMvc: MockMvc
    @Autowired lateinit var jdbc: JdbcTemplate
    @Autowired lateinit var accounts: AccountStore
    @Autowired lateinit var tokens: AccessTokenPort

    @Test
    fun `job proposal acceptance is atomic idempotent private and permits adjacent bookings`() {
        val fixture = fixture()
        val customer = createCustomer(fixture.admin)
        jdbc.update(
            "insert into customer_profiles(account_id,full_name,service_area_id,service_area,preferred_language,setup_complete,created_at,updated_at) values (?,'Sara Tefera','yeka','Yeka','en',true,now(),now())",
            customer,
        )
        val provider = createProvider(fixture)
        val losingProvider = createAccount(AccountRole.SERVICE_PROVIDER, fixture.admin, approved = false)
        val subcategory = UUID.randomUUID()
        jdbc.update("insert into service_categories(id,parent_id,name_en,name_am,active,created_at,updated_at) values (?,?,?, ?,true,now(),now())",
            subcategory, fixture.category, "Leak Repair", "ሌክ ጥገና")
        jdbc.update("insert into provider_service_categories(provider_id,category_id,created_at) values (?,?,now())", provider, subcategory)
        val createdRequest = mockMvc.post("/api/v1/customers/me/requests") {
            bearer(access(customer))
            contentType = MediaType.APPLICATION_JSON
            content = """{"type":"JOB_POSTING","categoryId":"$subcategory","title":"Kitchen Sink Leak Repair",
                "description":"Repair service needed for booking confirmation","generalArea":"Bole, Addis Ababa",
                "exactLocation":"Private apartment 42","preferredDate":"${LocalDate.now(ADDIS).plusDays(7)}"}"""
        }.andExpect {
            status { isOk() }
            jsonPath("$.title") { value("Kitchen Sink Leak Repair") }
        }.andReturn().response.contentAsString
        val request = UUID.fromString(JsonPath.read(createdRequest, "$.id"))
        jdbc.update("update service_requests set status = 'OPEN' where id = ?", request)
        mockMvc.get("/api/v1/providers/me/jobs/$request") { bearer(access(provider)) }.andExpect {
            status { isOk() }
            jsonPath("$.customerId") { value(customer.toString()) }
            jsonPath("$.customerName") { value("Sara Tefera") }
            jsonPath("$.customerProfileUrl") { value("/api/v1/providers/me/jobs/$request/customer") }
        }
        mockMvc.get("/api/v1/providers/me/jobs/$request/customer") { bearer(access(provider)) }.andExpect {
            status { isOk() }
            jsonPath("$.generalArea") { value("Yeka") }
            jsonPath("$.district.nameAm") { value("የካ") }
            jsonPath("$.reviewCount") { value(0) }
        }
        val proposal = createProposal(request, provider)
        val losingProposal = createProposal(request, losingProvider)
        val interval = intervalFor(provider, 9, 10)

        val response = accept(customer, proposal, interval)
        val bookingId = UUID.fromString(JsonPath.read(response, "$.id"))
        assertEquals("ACCEPTED", jdbc.queryForObject("select status from proposals where id = ?", String::class.java, proposal))
        assertEquals("REJECTED", jdbc.queryForObject("select status from proposals where id = ?", String::class.java, losingProposal))
        assertEquals("PROVIDER_SELECTED", jdbc.queryForObject("select status from service_requests where id = ?", String::class.java, request))
        mockMvc.get("/api/v1/providers/me/jobs") { bearer(access(provider)) }.andExpect {
            status { isOk() }
            jsonPath("$.totalItems") { value(0) }
        }
        mockMvc.get("/api/v1/providers/me/proposals") { bearer(access(provider)) }.andExpect {
            status { isOk() }
            jsonPath("$.totalItems") { value(1) }
            jsonPath("$.items[0].id") { value(proposal.toString()) }
            jsonPath("$.items[0].status") { value("ACCEPTED") }
        }
        assertEquals(1L, jdbc.queryForObject("select count(*) from bookings where request_id = ?", Long::class.java, request))

        val again = accept(customer, proposal, interval)
        assertEquals(bookingId.toString(), JsonPath.read(again, "$.id"))
        assertEquals(1L, jdbc.queryForObject("select count(*) from bookings where request_id = ?", Long::class.java, request))
        assertFailsWith<ProposalNotAcceptableException> {
            bookingService.confirm(customer, losingProposal, ConfirmBookingCommand(interval.first, interval.second))
        }

        mockMvc.get("/api/v1/providers/me/bookings/$bookingId") { bearer(access(provider)) }.andExpect {
            status { isOk() }; jsonPath("$.exactLocation") { value("Private apartment 42") }
            jsonPath("$.customerPhone") { value(jdbc.queryForObject("select phone from accounts where id=?", String::class.java, customer)) }
            jsonPath("$.title") { value("Kitchen Sink Leak Repair") }
            jsonPath("$.generalArea") { value("Bole, Addis Ababa") }
        }
        mockMvc.get("/api/v1/providers/me/bookings?current=true") { bearer(access(provider)) }.andExpect {
            status { isOk() }
            jsonPath("$.totalItems") { value(1) }
            jsonPath("$.items[0].id") { value(bookingId.toString()) }
            jsonPath("$.items[0].title") { value("Kitchen Sink Leak Repair") }
            jsonPath("$.items[0].customerName") { value("Sara Tefera") }
            jsonPath("$.items[0].category.name.en") { value("Leak Repair") }
            jsonPath("$.items[0].parentCategory.id") { value(fixture.category.toString()) }
            jsonPath("$.items[0].generalArea") { value("Bole, Addis Ababa") }
            jsonPath("$.items[0].scheduledStart") { value(interval.first.toInstant().toString()) }
            jsonPath("$.items[0].scheduledTimeZone") { value("Africa/Addis_Ababa") }
            jsonPath("$.items[0].scheduledLocalStart") { value("${interval.first.toLocalDate()}T09:00:00") }
            jsonPath("$.items[0].agreedPrice") { value(1200.0) }
            jsonPath("$.items[0].currency") { value("ETB") }
            jsonPath("$.items[0].status") { value("CONFIRMED") }
        }
        mockMvc.get("/api/v1/providers/me/bookings?current=true") { bearer(access(losingProvider)) }
            .andExpect { status { isOk() }; jsonPath("$.totalItems") { value(0) } }
        mockMvc.get("/api/v1/providers/me/bookings/$bookingId") { bearer(access(losingProvider)) }.andExpect { status { isForbidden() } }
        mockMvc.get("/api/v1/customers/me/bookings/$bookingId") { bearer(access(createCustomer(fixture.admin))) }.andExpect { status { isForbidden() } }
        mockMvc.get("/api/v1/providers?categoryId=${fixture.category}&requestedDate=${interval.first.atZoneSameInstant(ADDIS).toLocalDate()}&startTime=09:00:00&endTime=10:00:00")
            .andExpect { status { isOk() }; jsonPath("$.totalItems") { value(0) } }

        val adjacentCustomer = createCustomer(fixture.admin)
        val adjacentRequest = createRequest(adjacentCustomer, fixture.category, "JOB_POSTING", null)
        val adjacentProposal = createProposal(adjacentRequest, provider)
        val adjacent = intervalFor(provider, 10, 11)
        val adjacentResponse = mockMvc.post("/api/v1/customers/me/proposals/$adjacentProposal/accept") {
            bearer(access(adjacentCustomer))
            contentType = MediaType.APPLICATION_JSON
            content = """{"scheduledStart":"${adjacent.first}"}"""
        }.andExpect {
            status { isOk() }
            jsonPath("$.scheduledEnd") { value(adjacent.second.toInstant().toString()) }
        }.andReturn().response.contentAsString
        val adjacentBookingId = JsonPath.read<String>(adjacentResponse, "$.id")
        mockMvc.get("/api/v1/providers/me/bookings/$adjacentBookingId") { bearer(access(provider)) }.andExpect {
            status { isOk() }
            jsonPath("$.title") { value("Repair service needed for booking confirmation") }
        }
        val overlappingCustomer = createCustomer(fixture.admin)
        val overlappingRequest = createRequest(overlappingCustomer, fixture.category, "JOB_POSTING", null)
        val overlappingProposal = createProposal(overlappingRequest, provider)
        mockMvc.post("/api/v1/customers/me/proposals/$overlappingProposal/accept") {
            bearer(access(overlappingCustomer))
            contentType = MediaType.APPLICATION_JSON
            content = """{"scheduledStart":"${adjacent.first.plusMinutes(30)}"}"""
        }.andExpect {
            status { isConflict() }
            jsonPath("$.code") { value("BOOKING_SCHEDULE_CONFLICT") }
        }
        assertEquals(2L, jdbc.queryForObject("select count(*) from bookings where provider_id = ?", Long::class.java, provider))
    }

    @Test
    fun `direct invitation confirms while invalid unavailable and terminal proposals are rejected`() {
        val fixture = fixture()
        val customer = createCustomer(fixture.admin)
        val provider = createProvider(fixture)
        val title = "Replace kitchen shutoff valve"
        val locationUrl = "https://maps.app.goo.gl/ExampleShortPin"
        val directResponse = mockMvc.post("/api/v1/customers/me/requests") {
            bearer(access(customer))
            contentType = MediaType.APPLICATION_JSON
            content = """{"type":"DIRECT_INVITATION","providerId":"$provider","categoryId":"${fixture.category}",
                "title":"$title","description":"Please replace the valve under the sink.",
                "generalArea":"Bole","locationUrl":"$locationUrl","preferredDate":"${LocalDate.now(ADDIS).plusDays(7)}"}"""
        }.andExpect {
            status { isOk() }
            jsonPath("$.title") { value(title) }
            jsonPath("$.locationUrl") { value(locationUrl) }
            jsonPath("$.exactLocation") { doesNotExist() }
        }.andReturn().response.contentAsString
        val direct = UUID.fromString(JsonPath.read(directResponse, "$.id"))
        val invitation = jdbc.queryForObject("select id from invitations where request_id = ?", UUID::class.java, direct)
        assertNotification(provider, "INVITATION_RECEIVED", invitation.toString())
        mockMvc.get("/api/v1/providers/me/invitations") { bearer(access(provider)) }.andExpect {
            status { isOk() }
            jsonPath("$.items[0].title") { value(title) }
            jsonPath("$.items[0].locationUrl") { doesNotExist() }
        }
        mockMvc.get("/api/v1/providers/me/invitations/$invitation") { bearer(access(provider)) }.andExpect {
            status { isOk() }
            jsonPath("$.title") { value(title) }
            jsonPath("$.exactLocation") { doesNotExist() }
            jsonPath("$.locationUrl") { doesNotExist() }
        }
        mockMvc.post("/api/v1/providers/me/invitations/$invitation/accept") { bearer(access(provider)) }
            .andExpect { status { isOk() } }
        val submitted = mockMvc.post("/api/v1/providers/me/requests/$direct/proposals") {
            bearer(access(provider)); contentType = MediaType.APPLICATION_JSON
            content = """{"proposedPrice":1200,"expectedTimeline":"Two hours","providerMessage":"I can replace the valve."}"""
        }.andExpect { status { isOk() } }.andReturn().response.contentAsString
        val proposal = UUID.fromString(JsonPath.read(submitted, "$.id"))
        assertNotification(customer, "PROPOSAL_RECEIVED", proposal.toString())
        val conversation = jdbc.queryForObject("select id from conversations where request_id = ?", UUID::class.java, direct)
        for (participant in listOf(customer, provider)) {
            mockMvc.post("/api/v1/me/conversations") {
                bearer(access(participant)); contentType = MediaType.APPLICATION_JSON
                content = """{"proposalId":"$proposal"}"""
            }.andExpect { status { isCreated() }; jsonPath("$.id") { value(conversation.toString()) } }
        }
        mockMvc.post("/api/v1/me/conversations/$conversation/messages") {
            bearer(access(provider)); contentType = MediaType.APPLICATION_JSON
            content = """{"body":"Does the valve have a shutoff handle?"}"""
        }.andExpect { status { isCreated() } }
        mockMvc.get("/api/v1/me/conversations/$conversation/messages") { bearer(access(customer)) }
            .andExpect { status { isOk() }; jsonPath("$.items[0].body") { value("Does the valve have a shutoff handle?") } }
        mockMvc.post("/api/v1/me/conversations/$conversation/messages") {
            bearer(access(customer)); contentType = MediaType.APPLICATION_JSON
            content = """{"body":"Yes, there is a handle."}"""
        }.andExpect { status { isCreated() } }
        mockMvc.get("/api/v1/me/conversations/$conversation/messages") { bearer(access(provider)) }
            .andExpect { status { isOk() }; jsonPath("$.items[0].body") { value("Yes, there is a handle.") } }
        assertEquals(2, jdbc.queryForObject("select count(*)::int from messages where conversation_id=? and body is null and encrypted_body is not null", Int::class.java, conversation))
        val interval = intervalFor(provider, 11, 12)
        val confirmed = accept(customer, proposal, interval)
        val bookingId = JsonPath.read<String>(confirmed, "$.id")
        assertEquals("CONFIRMED", JsonPath.read<String>(confirmed, "$.status"))
        assertEquals(locationUrl, JsonPath.read<String>(confirmed, "$.locationUrl"))
        assertNotification(provider, "BOOKING_CONFIRMED", bookingId)
        mockMvc.post("/api/v1/me/conversations") {
            bearer(access(customer)); contentType = MediaType.APPLICATION_JSON
            content = """{"bookingId":"$bookingId"}"""
        }.andExpect { status { isCreated() }; jsonPath("$.id") { value(conversation.toString()) }; jsonPath("$.bookingId") { value(bookingId) } }
        repeat(2) {
            mockMvc.post("/api/v1/providers/me/bookings/$bookingId/start") { bearer(access(provider)) }.andExpect { status { isOk() } }
        }
        assertNotification(customer, "BOOKING_STARTED", bookingId)
        mockMvc.get("/api/v1/providers/me/bookings?current=true") { bearer(access(provider)) }.andExpect {
            status { isOk() }
            jsonPath("$.items[0].title") { value(title) }
            jsonPath("$.items[0].locationUrl") { value(locationUrl) }
        }
        mockMvc.get("/api/v1/providers/me/bookings/$bookingId") { bearer(access(provider)) }.andExpect {
            status { isOk() }
            jsonPath("$.title") { value(title) }
            jsonPath("$.locationUrl") { value(locationUrl) }
            jsonPath("$.exactLocation") { doesNotExist() }
        }
        val unrelatedProvider = createProvider(fixture)
        mockMvc.post("/api/v1/me/conversations") {
            bearer(access(unrelatedProvider)); contentType = MediaType.APPLICATION_JSON
            content = """{"proposalId":"$proposal"}"""
        }.andExpect { status { isNotFound() } }
        mockMvc.get("/api/v1/providers/me/bookings/$bookingId") { bearer(access(unrelatedProvider)) }
            .andExpect { status { isForbidden() } }

        val outsideRequest = createRequest(createCustomer(fixture.admin), fixture.category, "JOB_POSTING", null)
        val outsideProposal = createProposal(outsideRequest, provider)
        val outside = intervalFor(provider, 18, 19)
        assertFailsWith<com.skilledservices.platform.booking.domain.ProviderNotAvailableException> {
            bookingService.confirm(jdbc.queryForObject("select customer_id from service_requests where id=?", UUID::class.java, outsideRequest)!!,
                outsideProposal, ConfirmBookingCommand(outside.first, outside.second))
        }
        assertFailsWith<com.skilledservices.platform.booking.domain.BookingScheduleInvalidException> {
            bookingService.confirm(customer, proposal, ConfirmBookingCommand(interval.second, interval.first))
        }
        assertFailsWith<BookingNotOwnedException> {
            bookingService.confirm(createCustomer(fixture.admin), proposal, ConfirmBookingCommand(interval.first, interval.second))
        }
        mockMvc.delete("/api/v1/me") { bearer(access(customer)) }.andExpect { status { isNoContent() } }
        assertEquals(1, jdbc.queryForObject("select count(*)::int from messages where conversation_id=? and body='[Removed]' and encrypted_body is null", Int::class.java, conversation))
        mockMvc.get("/api/v1/providers/me/bookings/$bookingId") { bearer(access(provider)) }.andExpect {
            status { isGone() }
            jsonPath("$.code") { value("BOOKING_UNAVAILABLE") }
            jsonPath("$.detail") { value("Booking no longer available") }
            jsonPath("$.locationUrl") { doesNotExist() }
            jsonPath("$.exactLocation") { doesNotExist() }
        }
    }

    @Test
    fun `weekly tutoring and cleaning reserve every session atomically and cancellation releases the series`() {
        val admin = fixture()
        val sessionCategories = listOf("10000000-0000-4000-8000-000000000003", "11000000-0000-4000-8000-000000000026")
        for (categoryId in sessionCategories.map(UUID::fromString)) {
            val customer = createCustomer(admin.admin)
            val provider = createProvider(Fixture(admin.admin, categoryId))
            val request = createRequest(customer, categoryId, "JOB_POSTING", null)
            val submitted = mockMvc.post("/api/v1/providers/me/requests/$request/proposals") {
                bearer(access(provider)); contentType = MediaType.APPLICATION_JSON
                content = """{"proposedPrice":1200,"expectedTimeline":"Three weeks","providerMessage":"I can provide three weekly sessions.","weeklyOccurrences":3}"""
            }.andExpect {
                status { isOk() }
                jsonPath("$.weeklyOccurrences") { value(3) }
            }.andReturn().response.contentAsString
            val proposal = UUID.fromString(JsonPath.read(submitted, "$.id"))
            val (start, end) = intervalFor(provider, 9, 10)
            val otherCustomer = createCustomer(admin.admin)
            val otherRequest = createRequest(otherCustomer, categoryId, "JOB_POSTING", null)
            val otherProposal = createProposal(otherRequest, provider)
            val conflict = bookingService.confirm(otherCustomer, otherProposal, ConfirmBookingCommand(start.plusWeeks(1), end.plusWeeks(1)))
            fun confirmSeries(occurrences: Int? = null) = mockMvc.post("/api/v1/customers/me/proposals/$proposal/accept") {
                bearer(access(customer)); contentType = MediaType.APPLICATION_JSON
                val countField = occurrences?.let { ""","weeklyOccurrences":$it""" }.orEmpty()
                content = """{"scheduledStart":"$start"$countField}"""
            }
            confirmSeries(2).andExpect { status { isBadRequest() }; jsonPath("$.code") { value("BOOKING_RECURRENCE_INVALID") } }
            confirmSeries().andExpect { status { isConflict() }; jsonPath("$.code") { value("BOOKING_SCHEDULE_CONFLICT") } }
            assertEquals(0, jdbc.queryForObject("select count(*)::int from bookings where request_id=?", Int::class.java, request))
            bookingService.cancelCustomer(otherCustomer, conflict.booking.id, com.skilledservices.platform.booking.application.CancelBookingCommand(null))
            val response = confirmSeries().andExpect {
                status { isOk() }
                jsonPath("$.sessions.length()") { value(3) }
                jsonPath("$.sessions[2].scheduledStart") { value(start.plusWeeks(2).toInstant().toString()) }
                jsonPath("$.sessions[2].scheduledEnd") { value(end.plusWeeks(2).toInstant().toString()) }
            }.andReturn().response.contentAsString
            val bookingId = JsonPath.read<String>(response, "$.id")
            confirmSeries(3).andExpect { status { isOk() }; jsonPath("$.id") { value(bookingId) } }
            mockMvc.get("/api/v1/providers/me/bookings/$bookingId") { bearer(access(provider)) }
                .andExpect { status { isOk() }; jsonPath("$.sessions.length()") { value(3) } }
            assertTrue(bookingService.hasBlockingConflict(provider, start.plusWeeks(2).toInstant(), end.plusWeeks(2).toInstant()))
            bookingService.cancelCustomer(customer, UUID.fromString(bookingId), com.skilledservices.platform.booking.application.CancelBookingCommand(null))
            assertFalse(bookingService.hasBlockingConflict(provider, start.plusWeeks(2).toInstant(), end.plusWeeks(2).toInstant()))
        }
        val customer = createCustomer(admin.admin)
        val provider = createProvider(admin)
        val request = createRequest(customer, admin.category, "JOB_POSTING", null)
        mockMvc.post("/api/v1/providers/me/requests/$request/proposals") {
            bearer(access(provider)); contentType = MediaType.APPLICATION_JSON
            content = """{"proposedPrice":1200,"expectedTimeline":"Two weeks","providerMessage":"I can provide two weekly sessions.","weeklyOccurrences":2}"""
        }.andExpect { status { isBadRequest() } }
    }

    @Test
    fun `matching invitations close only after booking and customer photo requires the invitation relationship`() {
        val fixture = fixture()
        val otherCategory = fixture()
        val customer = createCustomer(fixture.admin)
        val winner = createProvider(fixture)
        val competitor = createProvider(fixture)
        val waiting = createProvider(fixture)
        val otherTrade = createProvider(otherCategory)
        jdbc.update(
            "insert into customer_profiles(account_id,full_name,service_area_id,service_area,preferred_language,setup_complete,created_at,updated_at,date_of_birth,gender) values (?,'Sara Tefera','bole','Bole','en',true,now(),now(),'1993-04-20','FEMALE')",
            customer,
        )
        val photo = ByteArrayOutputStream().also {
            ImageIO.write(BufferedImage(2, 2, BufferedImage.TYPE_INT_RGB), "png", it)
        }.toByteArray()
        mockMvc.multipart(org.springframework.http.HttpMethod.PUT, "/api/v1/me/profile-photo") {
            bearer(access(customer))
            file(MockMultipartFile("file", "profile.png", "image/png", photo))
        }.andExpect { status { isOk() } }

        fun invite(provider: UUID, category: UUID, description: String): Pair<UUID, UUID> {
            val body = mockMvc.post("/api/v1/customers/me/requests") {
                bearer(access(customer))
                contentType = MediaType.APPLICATION_JSON
                content = """{"type":"DIRECT_INVITATION","providerId":"$provider","categoryId":"$category",
                    "title":"Replace valve","description":"$description","generalArea":"Bole",
                    "exactLocation":"Private apartment 42","preferredDate":"${LocalDate.now(ADDIS).plusDays(7)}"}"""
            }.andExpect { status { isOk() } }.andReturn().response.contentAsString
            val requestId = UUID.fromString(JsonPath.read(body, "$.id"))
            val invitationId = jdbc.queryForObject("select id from invitations where request_id = ?", UUID::class.java, requestId)!!
            return requestId to invitationId
        }

        fun submit(provider: UUID, request: Pair<UUID, UUID>): UUID {
            mockMvc.post("/api/v1/providers/me/invitations/${request.second}/accept") { bearer(access(provider)) }
                .andExpect { status { isOk() } }
            val result = mockMvc.post("/api/v1/providers/me/requests/${request.first}/proposals") {
                bearer(access(provider))
                contentType = MediaType.APPLICATION_JSON
                content = """{"proposedPrice":900,"expectedTimeline":"Two hours","providerMessage":"I can replace the valve."}"""
            }.andExpect { status { isOk() } }.andReturn().response.contentAsString
            return UUID.fromString(JsonPath.read(result, "$.id"))
        }

        val first = invite(winner, fixture.category, "Replace the kitchen valve")
        val competing = invite(competitor, fixture.category, "replace  the kitchen valve")
        val pending = invite(waiting, fixture.category, "Replace the kitchen valve")
        val anotherTask = invite(waiting, fixture.category, "Replace the bathroom valve")
        val anotherTrade = invite(otherTrade, otherCategory.category, "Replace the kitchen valve")
        val winningProposal = submit(winner, first)
        val competingProposal = submit(competitor, competing)
        val profileUrl = "/api/v1/providers/me/invitations/${first.second}/customer"
        mockMvc.get("/api/v1/providers/me/invitations/${first.second}") { bearer(access(winner)) }.andExpect {
            status { isOk() }
            jsonPath("$.customerId") { value(customer.toString()) }
            jsonPath("$.customerName") { value("Sara Tefera") }
            jsonPath("$.customerProfileUrl") { value(profileUrl) }
        }
        val profileJson = mockMvc.get(profileUrl) { bearer(access(winner)) }.andExpect {
            status { isOk() }
            jsonPath("$.fullName") { value("Sara Tefera") }
            jsonPath("$.gender") { value("FEMALE") }
            jsonPath("$.dateOfBirth") { doesNotExist() }
            jsonPath("$.generalArea") { value("Bole") }
            jsonPath("$.district.nameAm") { value("ቦሌ") }
            jsonPath("$.reviewCount") { value(0) }
            jsonPath("$.phone") { doesNotExist() }
            jsonPath("$.email") { doesNotExist() }
            jsonPath("$.exactLocation") { doesNotExist() }
        }.andReturn().response.contentAsString
        val photoUrl = JsonPath.read<String>(profileJson, "$.profilePhotoUrl")
        mockMvc.get(photoUrl) { bearer(access(winner)) }.andExpect {
            status { isOk() }
            header { string("Cache-Control", "no-store") }
            content { bytes(photo) }
        }
        mockMvc.get(photoUrl) { bearer(access(competitor)) }.andExpect { status { isNotFound() } }
        mockMvc.get(photoUrl).andExpect { status { isUnauthorized() } }
        mockMvc.get(profileUrl) { bearer(access(customer)) }.andExpect { status { isForbidden() } }

        fun invitationStatus(provider: UUID, id: UUID, expected: String) {
            mockMvc.get("/api/v1/providers/me/invitations/$id") { bearer(access(provider)) }.andExpect {
                status { isOk() }
                jsonPath("$.invitationStatus") { value(expected) }
            }
        }
        invitationStatus(competitor, competing.second, "ACCEPTED")
        invitationStatus(waiting, pending.second, "PENDING")
        val confirmed = accept(customer, winningProposal, intervalFor(winner, 9, 10))
        val bookingId = JsonPath.read<String>(confirmed, "$.id")
        invitationStatus(competitor, competing.second, "UNAVAILABLE")
        mockMvc.get("/api/v1/providers/me/invitations/${competing.second}") { bearer(access(competitor)) }.andExpect {
            status { isOk() }
            jsonPath("$.myProposal.id") { value(competingProposal.toString()) }
            jsonPath("$.myProposal.status") { value("REJECTED") }
        }
        invitationStatus(waiting, pending.second, "UNAVAILABLE")
        invitationStatus(waiting, anotherTask.second, "PENDING")
        invitationStatus(otherTrade, anotherTrade.second, "PENDING")
        assertEquals("REJECTED", jdbc.queryForObject("select status from proposals where id = ?", String::class.java, competingProposal))
        assertFailsWith<ProposalNotAcceptableException> {
            val (start, end) = intervalFor(competitor, 9, 10)
            bookingService.confirm(customer, competingProposal, ConfirmBookingCommand(start, end))
        }

        mockMvc.post("/api/v1/providers/me/bookings/$bookingId/start") { bearer(access(winner)) }.andExpect { status { isOk() } }
        mockMvc.post("/api/v1/providers/me/bookings/$bookingId/report-complete") { bearer(access(winner)) }.andExpect { status { isOk() } }
        mockMvc.post("/api/v1/customers/me/bookings/$bookingId/confirm-completion") { bearer(access(customer)) }.andExpect { status { isOk() } }
        mockMvc.post("/api/v1/providers/me/bookings/$bookingId/customer-feedback") {
            bearer(access(winner))
            contentType = MediaType.APPLICATION_JSON
            content = """{"rating":5}"""
        }.andExpect { status { isCreated() } }
        mockMvc.get(profileUrl) { bearer(access(winner)) }.andExpect {
            status { isOk() }
            jsonPath("$.averageRating") { value(5.0) }
            jsonPath("$.reviewCount") { value(1) }
        }
        mockMvc.get("/api/v1/customers/me/profile") { bearer(access(customer)) }.andExpect {
            status { isOk() }
            jsonPath("$.averageRating") { value(5.0) }
            jsonPath("$.reviewCount") { value(1) }
        }
    }

    @Test
    fun `confirmation rechecks customer provider request and proposal state`() {
        val fixture = fixture()
        val interval = LocalDate.now(ADDIS).plusDays(7).atTime(14, 0).atZone(ADDIS).toOffsetDateTime() to
            LocalDate.now(ADDIS).plusDays(7).atTime(15, 0).atZone(ADDIS).toOffsetDateTime()

        val pendingCustomer = createAccount(AccountRole.CUSTOMER, fixture.admin, approved = false)
        val approvedProvider = createProvider(fixture)
        val pendingCustomerProposal = createProposal(createRequest(pendingCustomer, fixture.category, "JOB_POSTING", null), approvedProvider)
        assertFailsWith<BookingNotOwnedException> {
            bookingService.confirm(pendingCustomer, pendingCustomerProposal, ConfirmBookingCommand(interval.first, interval.second))
        }

        val customer = createCustomer(fixture.admin)
        val rejectedProvider = createProvider(fixture)
        jdbc.update("update marketplace_verifications set status='REJECTED', updated_at=now() where account_id=?", rejectedProvider)
        val rejectedProviderProposal = createProposal(createRequest(customer, fixture.category, "JOB_POSTING", null), rejectedProvider)
        assertFailsWith<ProviderNotEligibleException> {
            bookingService.confirm(customer, rejectedProviderProposal, ConfirmBookingCommand(interval.first, interval.second))
        }

        val deactivatedProvider = createProvider(fixture)
        jdbc.update("update accounts set status='DEACTIVATED', updated_at=now() where id=?", deactivatedProvider)
        val deactivatedProposal = createProposal(createRequest(customer, fixture.category, "JOB_POSTING", null), deactivatedProvider)
        assertFailsWith<ProviderNotEligibleException> {
            bookingService.confirm(customer, deactivatedProposal, ConfirmBookingCommand(interval.first, interval.second))
        }

        val activeProvider = createProvider(fixture)
        val cancelledRequest = createRequest(customer, fixture.category, "JOB_POSTING", null)
        val cancelledProposal = createProposal(cancelledRequest, activeProvider)
        jdbc.update("update service_requests set status='CANCELLED', cancelled_at=now(), updated_at=now() where id=?", cancelledRequest)
        assertFailsWith<ProposalNotAcceptableException> {
            bookingService.confirm(customer, cancelledProposal, ConfirmBookingCommand(interval.first, interval.second))
        }

        val openRequest = createRequest(customer, fixture.category, "JOB_POSTING", null)
        val rejectedProposal = createProposal(openRequest, activeProvider)
        jdbc.update("update proposals set status='REJECTED', rejected_at=now(), updated_at=now() where id=?", rejectedProposal)
        assertFailsWith<ProposalNotAcceptableException> {
            bookingService.confirm(customer, rejectedProposal, ConfirmBookingCommand(interval.first, interval.second))
        }
        assertEquals(0L, jdbc.queryForObject("select count(*) from bookings where request_id in (?,?)", Long::class.java, cancelledRequest, openRequest))
    }

    @Test
    fun `concurrent overlapping confirmations serialize on provider schedule and exactly one succeeds`() {
        val fixture = fixture()
        val provider = createProvider(fixture)
        val firstCustomer = createCustomer(fixture.admin)
        val secondCustomer = createCustomer(fixture.admin)
        val firstProposal = createProposal(createRequest(firstCustomer, fixture.category, "JOB_POSTING", null), provider)
        val secondProposal = createProposal(createRequest(secondCustomer, fixture.category, "JOB_POSTING", null), provider)
        val interval = intervalFor(provider, 13, 14)
        val start = CountDownLatch(1)
        val executor = Executors.newFixedThreadPool(2)
        val futures = listOf(firstCustomer to firstProposal, secondCustomer to secondProposal).map { (customer, proposal) ->
            executor.submit<Result<UUID>> {
                start.await()
                runCatching { bookingService.confirm(customer, proposal, ConfirmBookingCommand(interval.first, interval.second)).booking.id }
            }
        }
        start.countDown()
        val results = futures.map { it.get() }
        executor.shutdown()
        assertEquals(1, results.count { it.isSuccess })
        assertEquals(1, results.count { it.exceptionOrNull() is BookingScheduleConflictException })
        assertEquals(1L, jdbc.queryForObject("select count(*) from bookings where provider_id=? and scheduled_start < ? and scheduled_end > ?", Long::class.java,
            provider, interval.second.withOffsetSameInstant(ZoneOffset.UTC), interval.first.withOffsetSameInstant(ZoneOffset.UTC)))
    }

    private data class Fixture(val admin: UUID, val category: UUID)
    private fun fixture(): Fixture {
        val admin = createRawAccount(AccountRole.ADMIN, nextTestPhone())
        val category = UUID.randomUUID()
        jdbc.update("insert into service_categories(id,name_en,name_am,active,created_at,updated_at) values (?,?,?,true,now(),now())", category, "Category-$category", "ሙያ")
        return Fixture(admin, category)
    }

    private fun createCustomer(admin: UUID): UUID = createAccount(AccountRole.CUSTOMER, admin, approved = true)
    private fun createProvider(fixture: Fixture): UUID {
        val id = createAccount(AccountRole.SERVICE_PROVIDER, fixture.admin, approved = true)
        jdbc.update("insert into provider_profiles(account_id,professional_description,experience_years,service_area,pricing_summary,setup_complete,created_at,updated_at) values (?,?,5,'Addis Ababa','Fixed quote',true,now(),now())", id, "Experienced professional provider for booking tests")
        jdbc.update("insert into provider_profile_skills(provider_id,skill) values (?,?)", id, "Testing")
        jdbc.update("insert into provider_service_categories(provider_id,category_id,created_at) values (?,?,now())", id, fixture.category)
        jdbc.update("insert into provider_availability(provider_id,available,updated_at) values (?,true,now())", id)
        DayOfWeek.entries.forEach { day ->
            jdbc.update("insert into provider_availability_ranges(id,provider_id,day_of_week,start_time,end_time) values (?,?,?,'08:00','17:00')", UUID.randomUUID(), id, day.name)
        }
        return id
    }

    private fun createAccount(role: AccountRole, admin: UUID, approved: Boolean): UUID {
        val id = createRawAccount(role, if (role == AccountRole.CUSTOMER) nextTestPhone() else null)
        if (role != AccountRole.ADMIN) {
            val status = if (approved) "APPROVED" else "PENDING"
            val subject = if (role == AccountRole.CUSTOMER) "CUSTOMER" else "PROVIDER"
            if (approved) jdbc.update("insert into marketplace_verifications(id,account_id,subject_role,status,submitted_at,reviewed_at,reviewer_admin_id,decision_note,created_at,updated_at) values (?,?,?, ?,now(),now(),?,'approved',now(),now())", UUID.randomUUID(), id, subject, status, admin)
            else jdbc.update("insert into marketplace_verifications(id,account_id,subject_role,status,created_at,updated_at) values (?,?,?,'PENDING',now(),now())", UUID.randomUUID(), id, subject)
        }
        return id
    }

    private fun nextTestPhone() = "+251${phoneSequence.getAndIncrement()}"
    private fun createRawAccount(role: AccountRole, phone: String?): UUID {
        val id = UUID.randomUUID()
        jdbc.update("insert into accounts(id,email,phone,password_hash,status,email_verified,phone_verified,credential_version,created_at,updated_at) values (?,?,?,'hash','ACTIVE',true,false,1,now(),now())", id, "$role-$id@example.test", phone)
        jdbc.update("insert into account_roles(account_id,role) values (?,?)", id, role.name)
        return id
    }

    private fun createRequest(customer: UUID, category: UUID, type: String, provider: UUID?): UUID {
        val id = UUID.randomUUID()
        jdbc.update("insert into service_requests(id,customer_id,request_type,status,category_id,provider_id,description,general_area,exact_location,preferred_date,created_at,updated_at) values (?,?,?,'OPEN',?,?,?,'Bole','Private apartment 42',?,now(),now())",
            id, customer, type, category, provider, "Repair service needed for booking confirmation", LocalDate.now(ADDIS).plusDays(7))
        return id
    }

    private fun createProposal(request: UUID, provider: UUID): UUID {
        val id = UUID.randomUUID()
        jdbc.update("insert into proposals(id,request_id,provider_id,proposed_price,expected_timeline,provider_message,status,created_at,updated_at) values (?,?,?,1200.00,'Two hours','Professional service proposal','PENDING',now(),now())", id, request, provider)
        return id
    }

    private fun intervalFor(provider: UUID, startHour: Int, endHour: Int): Pair<OffsetDateTime, OffsetDateTime> {
        val date = LocalDate.now(ADDIS).plusDays(7)
        return date.atTime(startHour, 0).atZone(ADDIS).toOffsetDateTime() to date.atTime(endHour, 0).atZone(ADDIS).toOffsetDateTime()
    }

    private fun accept(customer: UUID, proposal: UUID, interval: Pair<OffsetDateTime, OffsetDateTime>) = mockMvc.post("/api/v1/customers/me/proposals/$proposal/accept") {
        bearer(access(customer)); contentType = MediaType.APPLICATION_JSON
        content = """{"scheduledStart":"${interval.first}","scheduledEnd":"${interval.second}"}"""
    }.andExpect { status { isOk() } }.andReturn().response.contentAsString

    private fun access(id: UUID) = tokens.issue(accounts.findById(id)!!, UUID.randomUUID(), Instant.now()).value

    private fun assertNotification(accountId: UUID, type: String, relatedId: String) {
        val response = mockMvc.get("/api/v1/me/notifications") { bearer(access(accountId)) }
            .andExpect { status { isOk() } }.andReturn().response.contentAsString
        assertEquals(listOf(relatedId), JsonPath.read<List<String>>(response, "$.items[?(@.type == '$type')].relatedEntityId"))
    }
    private fun org.springframework.test.web.servlet.MockHttpServletRequestDsl.bearer(token: String) { header("Authorization", "Bearer $token") }

    companion object {
        private val ADDIS = ZoneId.of("Africa/Addis_Ababa")
        private val phoneSequence = AtomicLong(900_000_000L)
        @Container @ServiceConnection @JvmStatic val postgres = PostgreSQLContainer("postgres:17-alpine")
    }
}
