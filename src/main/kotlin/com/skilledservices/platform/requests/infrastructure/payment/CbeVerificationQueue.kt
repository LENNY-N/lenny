package com.skilledservices.platform.requests.infrastructure.payment

import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.stereotype.Repository
import java.sql.Timestamp
import java.time.Instant
import java.util.UUID

data class CbeVerificationClaim(
    val paymentId: UUID,
    val reference: String,
    val payerAccountHint: String,
    val attempts: Int,
    val leaseId: UUID,
)

@Repository
class CbeVerificationQueue(private val jdbc: JdbcTemplate) {
    fun nextAttemptAt(paymentId: UUID): Instant? = jdbc.query(
        "SELECT cbe_next_attempt_at FROM posting_fee_transactions WHERE id = ? AND status = 'PENDING'",
        { row, _ -> row.getTimestamp(1)?.toInstant() }, paymentId,
    ).firstOrNull()

    fun enqueue(paymentId: UUID, reference: String, payerAccountHint: String, now: Instant) {
        jdbc.update(
            """
            UPDATE posting_fee_transactions
            SET cbe_reference = ?, cbe_payer_account_hint = ?, cbe_next_attempt_at = ?
            WHERE id = ?
            """.trimIndent(), reference, payerAccountHint, Timestamp.from(now), paymentId,
        )
    }

    fun matchesSubmission(paymentId: UUID, reference: String, payerAccountHint: String) =
        jdbc.queryForObject(
            """
            SELECT EXISTS (SELECT 1 FROM posting_fee_transactions
                WHERE id = ? AND cbe_reference = ? AND cbe_payer_account_hint = ?)
            """.trimIndent(), Boolean::class.java, paymentId, reference, payerAccountHint,
        ) == true

    fun isUnqueued(paymentId: UUID) =
        jdbc.queryForObject("SELECT cbe_reference IS NULL FROM posting_fee_transactions WHERE id = ?",
            Boolean::class.java, paymentId) == true

    fun submissionCount(customerId: UUID, since: Instant): Int =
        jdbc.queryForObject(
            "SELECT count(*) FROM posting_fee_transactions WHERE provider_identifier = 'cbe' AND customer_id = ? AND created_at >= ?",
            Int::class.java, customerId, Timestamp.from(since),
        ) ?: 0

    fun claim(now: Instant): CbeVerificationClaim? {
        val leaseId = UUID.randomUUID()
        return jdbc.query(
            """
            WITH due AS (
                SELECT id FROM posting_fee_transactions
                WHERE provider_identifier = 'cbe' AND status = 'PENDING'
                  AND cbe_next_attempt_at <= ? AND (cbe_lease_until IS NULL OR cbe_lease_until <= ?)
                ORDER BY cbe_next_attempt_at, id LIMIT 1 FOR UPDATE SKIP LOCKED
            )
            UPDATE posting_fee_transactions payment
            SET cbe_lease_id = ?, cbe_lease_until = ?
            FROM due WHERE payment.id = due.id
            RETURNING payment.id, payment.cbe_reference, payment.cbe_payer_account_hint, payment.cbe_attempts
            """.trimIndent(),
            { rs, _ -> CbeVerificationClaim(rs.getObject("id", UUID::class.java), rs.getString("cbe_reference"),
                rs.getString("cbe_payer_account_hint"), rs.getInt("cbe_attempts"), leaseId) },
            Timestamp.from(now), Timestamp.from(now), leaseId, Timestamp.from(now.plusSeconds(120)),
        ).singleOrNull()
    }

    fun ownsLease(claim: CbeVerificationClaim) =
        jdbc.queryForObject(
            "SELECT EXISTS (SELECT 1 FROM posting_fee_transactions WHERE id = ? AND cbe_lease_id = ?)",
            Boolean::class.java, claim.paymentId, claim.leaseId,
        ) == true

    fun lockReference(referenceDigest: String) {
        jdbc.query("SELECT pg_advisory_xact_lock(hashtextextended('posting-fee:cbe:' || ?, 0))",
            { rs -> rs.next() }, referenceDigest)
    }

    fun reschedule(claim: CbeVerificationClaim, nextAttempt: Instant) {
        jdbc.update(
            """
            UPDATE posting_fee_transactions SET cbe_attempts = ?, cbe_next_attempt_at = ?,
                cbe_lease_id = NULL, cbe_lease_until = NULL WHERE id = ? AND cbe_lease_id = ?
            """.trimIndent(), claim.attempts + 1, Timestamp.from(nextAttempt), claim.paymentId, claim.leaseId,
        )
    }

    fun complete(claim: CbeVerificationClaim) {
        jdbc.update(
            """
            UPDATE posting_fee_transactions SET cbe_attempts = ?, cbe_next_attempt_at = NULL,
                cbe_lease_id = NULL, cbe_lease_until = NULL, cbe_reference = NULL, cbe_payer_account_hint = NULL
            WHERE id = ? AND cbe_lease_id = ?
            """.trimIndent(), claim.attempts + 1, claim.paymentId, claim.leaseId,
        )
    }
}
