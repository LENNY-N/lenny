package com.skilledservices.platform.requests

import com.jayway.jsonpath.JsonPath
import com.skilledservices.platform.identity.application.AuthResult
import com.skilledservices.platform.identity.application.AuthService
import com.skilledservices.platform.identity.application.ClientContext
import com.skilledservices.platform.identity.application.RegistrationCommand
import com.skilledservices.platform.identity.domain.*
import com.skilledservices.platform.profiles.domain.MarketplaceVerificationStatus
import com.skilledservices.platform.profiles.domain.MarketplaceVerificationStore
import com.skilledservices.platform.requests.application.CbePostingFeeVerification
import com.skilledservices.platform.requests.application.CbePostingFeeWorker
import com.skilledservices.platform.requests.infrastructure.payment.CbeReceipt
import com.skilledservices.platform.requests.infrastructure.payment.CbeVerificationQueue
import com.skilledservices.platform.requests.infrastructure.payment.PostingFeeProperties
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.mockito.Mockito
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.test.context.TestConfiguration
import org.springframework.boot.testcontainers.service.connection.ServiceConnection
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Primary
import org.springframework.http.MediaType
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean
import org.springframework.test.web.servlet.*
import org.testcontainers.junit.jupiter.Container
import org.testcontainers.junit.jupiter.Testcontainers
import org.testcontainers.postgresql.PostgreSQLContainer
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZoneOffset
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.test.*

@SpringBootTest(properties = [
    "platform.posting-fee.provider=cbe",
    "platform.security.access-token-ttl=PT1H",
    "platform.posting-fee.amount=150.00",
    "platform.posting-fee.currency=ETB",
    "platform.posting-fee.cbe-receiver-account=1234567890123",
    "platform.posting-fee.cbe-receiver-name=Lenny Test Receiver",
    "platform.posting-fee.cbe-poll-cron=-",
    "platform.protected-storage.local-root=build/test-protected-cbe",
])
@AutoConfigureMockMvc
@Testcontainers
class CbePostingFeePostgresIntegrationTest {
    @Autowired lateinit var mvc: MockMvc
    @Autowired lateinit var authService: AuthService
    @Autowired lateinit var accounts: AccountStore
    @Autowired lateinit var passwordHash: PasswordHashPort
    @Autowired lateinit var verificationStore: MarketplaceVerificationStore
    @Autowired lateinit var jdbc: JdbcTemplate
    @Autowired lateinit var clock: TestClock
    @Autowired lateinit var queue: CbeVerificationQueue
    @Autowired lateinit var worker: CbePostingFeeWorker
    @Autowired lateinit var verification: CbePostingFeeVerification
    @MockitoSpyBean lateinit var client: com.skilledservices.platform.requests.infrastructure.payment.CbeReceiptClient
    @MockitoSpyBean lateinit var postingFeeProperties: PostingFeeProperties

    @BeforeEach
    fun resetTime() {
        clock.now = Instant.now().minusSeconds(5).truncatedTo(java.time.temporal.ChronoUnit.SECONDS)
    }

    @Test
    fun `authorized posting waits through retries then verifies and notifies once even on replay`() {
        val customer = approvedCustomer()
        val outsider = approvedCustomer()
        mvc.put("/api/v1/me/preferences") {
            bearer(customer)
            contentType = MediaType.APPLICATION_JSON
            content = """{"preferredLanguage":"EN","marketplaceNotificationsEnabled":false}"""
        }.andExpect { status { isOk() } }
        val job = newJob(customer)
        val otherJob = newJob(customer)
        val reference = newReference()
        val receipt = receipt(reference)
        Mockito.doThrow(IllegalStateException("temporary lookup failure"))
            .doReturn(null, null, receipt, receipt).`when`(client).fetch(reference)

        mvc.get("/api/v1/customers/me/requests/$job/posting-fee") { bearer(customer) }.andExpect {
            status { isOk() }
            jsonPath("$.paymentRequired") { value(true) }
            jsonPath("$.paymentProvider") { value("cbe") }
            jsonPath("$.receiverAccount") { exists() }
            jsonPath("$.receiverName") { exists() }
            jsonPath("$.published") { value(false) }
        }

        submit(outsider, job, reference).andExpect { status { isForbidden() } }
        submit(customer, job, "bad-reference").andExpect { status { isBadRequest() } }
        val pending = submit(customer, job, reference).andExpect {
            status { isOk() }
            jsonPath("$.status") { value("PENDING") }
            jsonPath("$.published") { value(false) }
        }.andReturn().response.contentAsString
        assertFalse(pending.contains(reference))
        assertFalse(pending.contains(PAYER_ACCOUNT))
        submit(customer, job, reference).andExpect { status { isOk() } }
        submit(customer, job, newReference()).andExpect { status { isConflict() } }
        mvc.post("/api/v1/payment-webhooks/cbe") {
            contentType = MediaType.APPLICATION_JSON
            content = """{"outcome":"SUCCESS"}"""
        }.andExpect { status { isUnauthorized() } }

        worker.verifyDuePayment()
        listOf(45L, 90L, 900L).forEach { delay ->
            checkStatus(customer, job, "PENDING", published = false)
            mvc.get("/api/v1/customers/me/requests/$job/posting-fee") { bearer(customer) }.andExpect {
                jsonPath("$.verificationRetryAt") { value(clock.instant().plusSeconds(delay).toString()) }
            }
            clock.advance(delay - 1)
            worker.verifyDuePayment()
            clock.advance(1)
            worker.verifyDuePayment()
        }
        Mockito.verify(client, Mockito.times(4)).fetch(reference)
        checkStatus(customer, job, "SUCCESSFUL", published = true)
        assertEquals(1, notificationCount(customer))
        submit(customer, job, reference).andExpect { status { isConflict() } }

        submit(customer, otherJob, reference).andExpect { status { isOk() } }
        worker.verifyDuePayment()
        checkStatus(customer, otherJob, "FAILED", false, "CBE_RECEIPT_MISMATCH")
        assertEquals(1, notificationCount(customer))
        assertEquals(0, jdbc.queryForObject(
            "SELECT count(*) FROM posting_fee_transactions WHERE cbe_reference = ?", Int::class.java, reference,
        ))
    }

    @Test
    fun `four bank failures exhaust retries and a lost worker lease can recover safely`() {
        val customer = approvedCustomer()
        val job = newJob(customer)
        val reference = newReference()
        Mockito.doReturn(null).`when`(client).fetch(reference)
        submit(customer, job, reference).andExpect { status { isOk() } }
        val abandoned = assertNotNull(queue.claim(clock.instant()))
        assertNull(queue.claim(clock.instant()))

        clock.advance(120)
        worker.verifyDuePayment()
        verification.finish(abandoned, receipt(reference))
        checkStatus(customer, job, "PENDING", false)
        listOf(45L, 90L, 900L).forEach { delay ->
            clock.advance(delay)
            worker.verifyDuePayment()
        }
        checkStatus(customer, job, "FAILED", false, "CBE_RECEIPT_UNAVAILABLE")
        clock.advance(900)
        worker.verifyDuePayment()
        Mockito.verify(client, Mockito.times(4)).fetch(reference)
        assertEquals(0, notificationCount(customer))
    }

    @Test
    fun `receipt mismatch stays unpaid and corrected transfer can be submitted`() {
        val customer = approvedCustomer()
        val job = newJob(customer)
        listOf<(CbeReceipt) -> CbeReceipt>(
            { it.copy(amount = "149.99".toBigDecimal()) },
            { it.copy(currency = "USD") },
            { it.copy(receiverName = "Wrong Receiver") },
            { it.copy(receiverAccount = "19123") },
            { it.copy(payerAccount = "10000") },
            { it.copy(reference = "FTMISMATCH123") },
            { it.copy(transferredAt = clock.instant().minusSeconds(300)) },
            { it.copy(transferredAt = clock.instant().plusSeconds(121)) },
        ).forEach { mismatch ->
            clock.advance(1)
            val reference = newReference()
            Mockito.doReturn(mismatch(receipt(reference))).`when`(client).fetch(reference)
            submit(customer, job, reference).andExpect { status { isOk() } }
            worker.verifyDuePayment()
            checkStatus(customer, job, "FAILED", false, "CBE_RECEIPT_MISMATCH")
        }
        assertEquals(0, notificationCount(customer))
        clock.advance(1)
        val corrected = newReference()
        Mockito.doReturn(receipt(corrected)).`when`(client).fetch(corrected)
        submit(customer, job, corrected).andExpect { status { isOk() } }
        worker.verifyDuePayment()
        checkStatus(customer, job, "SUCCESSFUL", true)
        assertEquals(1, notificationCount(customer))
    }

    @Test
    fun `relaxed receipt timing accepts transfers outside the window and still rejects mismatches and reuse`() {
        Mockito.doReturn(false).`when`(postingFeeProperties).cbeEnforceReceiptTimeWindow
        val customer = approvedCustomer()
        val oldTransfer = clock.instant().minusSeconds(86_400)
        val wrongAmountJob = newJob(customer)
        val wrongAmountReference = newReference()
        Mockito.doReturn(receipt(wrongAmountReference).copy(transferredAt = oldTransfer, amount = "149.99".toBigDecimal()))
            .`when`(client).fetch(wrongAmountReference)
        submit(customer, wrongAmountJob, wrongAmountReference).andExpect { status { isOk() } }
        worker.verifyDuePayment()
        checkStatus(customer, wrongAmountJob, "FAILED", false, "CBE_RECEIPT_MISMATCH")

        listOf(oldTransfer, clock.instant().plusSeconds(300)).forEach { transferTime ->
            val job = newJob(customer)
            val reference = newReference()
            Mockito.doReturn(receipt(reference).copy(transferredAt = transferTime)).`when`(client).fetch(reference)
            submit(customer, job, reference).andExpect { status { isOk() } }
            worker.verifyDuePayment()
            checkStatus(customer, job, "SUCCESSFUL", true)

            val replayJob = newJob(customer)
            submit(customer, replayJob, reference).andExpect { status { isOk() } }
            worker.verifyDuePayment()
            checkStatus(customer, replayJob, "FAILED", false, "CBE_RECEIPT_MISMATCH")
        }
        assertEquals(2, notificationCount(customer))
    }

    @Test
    fun `concurrent claims of the same bank receipt can publish only one job`() {
        val customer = approvedCustomer()
        val jobs = listOf(newJob(customer), newJob(customer))
        val reference = newReference()
        jobs.forEach { job -> submit(customer, job, reference).andExpect { status { isOk() } } }
        val claims = List(2) { assertNotNull(queue.claim(clock.instant())) }
        val receipt = receipt(reference)
        val executor = Executors.newFixedThreadPool(2)
        val gate = CountDownLatch(1)
        try {
            val workers = claims.map { claim ->
                executor.submit {
                    check(gate.await(5, TimeUnit.SECONDS))
                    verification.finish(claim, receipt)
                }
            }
            gate.countDown()
            workers.forEach { it.get(10, TimeUnit.SECONDS) }
        } finally {
            executor.shutdownNow()
        }
        val states = jobs.map { job ->
            val body = mvc.get("/api/v1/customers/me/requests/$job/posting-fee") { bearer(customer) }
                .andExpect { status { isOk() } }.andReturn().response.contentAsString
            JsonPath.read<String>(body, "$.transactionStatus")
        }
        assertEquals(listOf("FAILED", "SUCCESSFUL"), states.sorted())
        assertEquals(1, notificationCount(customer))
    }

    private fun receipt(reference: String) = CbeReceipt(
        reference, "14567", "Lenny Test Receiver", "10123", "150.00".toBigDecimal(), "ETB", clock.instant(),
    )

    private fun newReference() = "FT" + UUID.randomUUID().toString().replace("-", "").take(12).uppercase()

    private fun submit(customer: AuthResult, job: UUID, reference: String) =
        mvc.post("/api/v1/customers/me/requests/$job/posting-fee/payments") {
            bearer(customer)
            contentType = MediaType.APPLICATION_JSON
            content = """{"bankAccount":"$PAYER_ACCOUNT","transactionReference":"$reference"}"""
        }

    private fun checkStatus(customer: AuthResult, job: UUID, state: String, published: Boolean, failure: String? = null) {
        mvc.get("/api/v1/customers/me/requests/$job/posting-fee") { bearer(customer) }.andExpect {
            status { isOk() }
            jsonPath("$.transactionStatus") { value(state) }
            jsonPath("$.published") { value(published) }
            if (failure != null) jsonPath("$.failureCode") { value(failure) }
        }
    }

    private fun notificationCount(customer: AuthResult): Int {
        val body = mvc.get("/api/v1/me/notifications") { bearer(customer) }
            .andExpect { status { isOk() } }.andReturn().response.contentAsString
        val notifications = JsonPath.read<List<Map<String, String>>>(body, "$.items")
        return notifications.count { it["type"] == "PAYMENT_VERIFIED" && it["title"] == "Payment verified" }
    }

    private fun newJob(customer: AuthResult): UUID {
        val date = LocalDate.now(clock).plusDays(4)
        val body = mvc.post("/api/v1/customers/me/requests") {
            bearer(customer)
            contentType = MediaType.APPLICATION_JSON
            content = """{"type":"JOB_POSTING","categoryId":"10000000-0000-4000-8000-000000000001","description":"Repair a leaking kitchen pipe","generalArea":"Bole","exactLocation":"Test apartment","preferredDate":"$date"}"""
        }.andExpect { status { isOk() } }.andReturn().response.contentAsString
        val id = UUID.fromString(JsonPath.read(body, "$.id"))
        mvc.post("/api/v1/customers/me/requests/$id/request-publication") { bearer(customer) }
            .andExpect { status { isOk() } }
        return id
    }

    private fun approvedCustomer(): AuthResult {
        val customer = authService.registerCustomer(
            RegistrationCommand("cbe-${UUID.randomUUID()}@example.com", null, "correct-horse-battery-staple"),
            ClientContext("cbe-posting-fee-test", "127.0.0.1"),
        )
        val now = clock.instant()
        val admin = accounts.save(Account(UUID.randomUUID(), "admin-${UUID.randomUUID()}@example.com", null,
            passwordHash.hash("test-admin-password"), AccountStatus.ACTIVE, setOf(AccountRole.ADMIN), true, false, 1, now, now))
        val verification = verificationStore.findByAccountId(customer.account.id).single()
        verificationStore.save(verification.copy(status = MarketplaceVerificationStatus.APPROVED,
            submittedAt = now, reviewedAt = now, reviewerAdminId = admin.id, decisionNote = "Test approval", updatedAt = now))
        return customer
    }

    private fun MockHttpServletRequestDsl.bearer(customer: AuthResult) {
        header("Authorization", "Bearer ${customer.accessToken}")
    }

    class TestClock : Clock() {
        var now: Instant = Instant.now()
        override fun instant() = now
        override fun getZone(): ZoneId = ZoneOffset.UTC
        override fun withZone(zone: ZoneId): Clock = fixed(now, zone)
        fun advance(seconds: Long) { now = now.plusSeconds(seconds) }
    }

    @TestConfiguration
    class ClockConfiguration {
        @Bean @Primary fun testClock() = TestClock()
    }

    companion object {
        private const val PAYER_ACCOUNT = "1230000004567"
        @Container @ServiceConnection @JvmStatic val postgres = PostgreSQLContainer("postgres:17-alpine")
    }
}
