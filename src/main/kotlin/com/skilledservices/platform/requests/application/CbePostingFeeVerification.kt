package com.skilledservices.platform.requests.application

import com.skilledservices.platform.requests.domain.*
import com.skilledservices.platform.requests.infrastructure.payment.*
import org.slf4j.LoggerFactory
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty
import org.springframework.scheduling.annotation.Scheduled
import org.springframework.stereotype.Component
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.security.MessageDigest
import java.time.Clock
import java.time.temporal.ChronoUnit
import java.util.HexFormat
import java.util.UUID

@Service
@ConditionalOnProperty(prefix = "platform.posting-fee", name = ["provider"], havingValue = CBE_PROVIDER)
class CbePostingFeeVerification(
    private val coordinator: PostingFeeTransactionCoordinator,
    private val payments: PostingFeeTransactionStore,
    private val requests: ServiceRequestStore,
    private val queue: CbeVerificationQueue,
    private val lookup: CbeReceiptLookup,
    private val clock: Clock,
    private val properties: PostingFeeProperties,
) {
    @Transactional
    fun submit(customerId: UUID, requestId: UUID, payerAccount: String, reference: String): PostingFeePaymentResult {
        if (!cbeAccountPattern.matches(payerAccount) || !cbeReferencePattern.matches(reference)) {
            throw InvalidCbePaymentDetailsException()
        }
        val now = clock.instant()
        val hint = accountHint(payerAccount)
        requests.lockCustomerSelection(customerId)
        val payment = coordinator.preparePending(customerId, requestId, CBE_PROVIDER)
        if (payment.providerIdentifier != CBE_PROVIDER) throw InvalidRequestStateException("Another payment is already pending")
        if (!queue.matchesSubmission(payment.id, reference, hint)) {
            if (queue.submissionCount(customerId, now.minusSeconds(900)) > MAX_SUBMISSIONS) {
                throw CbePaymentSubmissionLimitException()
            }
            if (!queue.isUnqueued(payment.id)) throw InvalidRequestStateException("A CBE verification is already pending")
            queue.enqueue(payment.id, reference, hint, now)
        }
        return PostingFeePaymentResult(payment, null, published = false)
    }

    @Transactional
    fun finish(claim: CbeVerificationClaim, receipt: CbeReceipt?) {
        val requestId = payments.findRequestId(claim.paymentId) ?: return
        val request = requests.findByIdForUpdate(requestId) ?: return
        val payment = payments.findByIdForUpdate(claim.paymentId) ?: return
        if (payment.status != PostingFeeStatus.PENDING || !queue.ownsLease(claim)) return
        val now = clock.instant()
        val failure = when {
            request.status != ServiceRequestStatus.AWAITING_POSTING_FEE -> "REQUEST_NOT_AWAITING_PAYMENT"
            receipt == null -> {
                val retryDelay = retryDelays.getOrNull(claim.attempts)
                if (retryDelay != null) {
                    queue.reschedule(claim, now.plusSeconds(retryDelay))
                    return
                }
                "CBE_RECEIPT_UNAVAILABLE"
            }
            !matches(claim, payment, request, receipt) -> "CBE_RECEIPT_MISMATCH"
            else -> applyReceipt(payment, claim.reference, receipt)
        }
        if (failure != null) coordinator.recordFailure(payment.id, failure, "POSTING_FEE_FAILED")
        queue.complete(claim)
    }

    private fun matches(claim: CbeVerificationClaim, payment: PostingFeeTransaction, request: ServiceRequest, receipt: CbeReceipt) =
        receipt.reference == claim.reference &&
            accountHint(receipt.payerAccount) == claim.payerAccountHint &&
            lookup.matchesReceiver(receipt) &&
            receipt.amount.compareTo(payment.amount) == 0 && receipt.currency == payment.currency &&
            (!properties.cbeEnforceReceiptTimeWindow ||
                (!receipt.transferredAt.isBefore(request.createdAt.truncatedTo(ChronoUnit.SECONDS)) &&
                    !receipt.transferredAt.isAfter(payment.createdAt.plusSeconds(120))))

    private fun applyReceipt(payment: PostingFeeTransaction, reference: String, receipt: CbeReceipt): String? {
        val digest = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(reference.toByteArray(Charsets.US_ASCII)))
        queue.lockReference(digest)
        if (payments.findByProviderEvent(CBE_PROVIDER, digest) != null) return "CBE_RECEIPT_MISMATCH"
        val result = coordinator.applyVerifiedEvent(
            VerifiedPaymentEvent(payment.id, CBE_PROVIDER, digest, digest, VerifiedPaymentOutcome.SUCCESS,
                receipt.amount, receipt.currency, failureCode = null),
        )
        return if (result.payment.id == payment.id && result.payment.status == PostingFeeStatus.SUCCESSFUL) null
        else "CBE_RECEIPT_MISMATCH"
    }

    private companion object {
        val retryDelays = listOf(45L, 90L, 900L)
        const val MAX_SUBMISSIONS = 10
    }
}

@Component
@ConditionalOnProperty(prefix = "platform.posting-fee", name = ["provider"], havingValue = CBE_PROVIDER)
class CbePostingFeeWorker(
    private val queue: CbeVerificationQueue,
    private val lookup: CbeReceiptLookup,
    private val verification: CbePostingFeeVerification,
    private val clock: Clock,
) {
    private val logger = LoggerFactory.getLogger(javaClass)

    @Scheduled(cron = "\${platform.posting-fee.cbe-poll-cron:*/2 * * * * *}")
    fun verifyDuePayment() {
        val claim = queue.claim(clock.instant()) ?: return
        try {
            val receipt = try {
                lookup.fetch(claim.reference)
            } catch (_: RuntimeException) {
                logger.warn("CBE receipt lookup failed; using the posting fee retry schedule.")
                null
            }
            verification.finish(claim, receipt)
        } catch (_: RuntimeException) {
            logger.warn("CBE posting fee check did not complete. The lease will expire and the check will be retried.")
        }
    }
}
