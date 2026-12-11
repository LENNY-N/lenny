package com.skilledservices.platform.booking.domain

import com.skilledservices.platform.shared.pagination.PageSlice
import java.math.BigDecimal
import java.time.Instant
import java.util.UUID

enum class BookingStatus { CONFIRMED, IN_PROGRESS, COMPLETION_PENDING, COMPLETED, UNDER_REVIEW, CANCELLED }
enum class BookingActorContext { CUSTOMER, PROVIDER, SYSTEM }

enum class BookingAction(val actor: BookingActorContext, val fromStatus: BookingStatus, val targetStatus: BookingStatus) {
    START(BookingActorContext.PROVIDER, BookingStatus.CONFIRMED, BookingStatus.IN_PROGRESS),
    REPORT_COMPLETE(BookingActorContext.PROVIDER, BookingStatus.IN_PROGRESS, BookingStatus.COMPLETION_PENDING),
    CONFIRM_COMPLETION(BookingActorContext.CUSTOMER, BookingStatus.COMPLETION_PENDING, BookingStatus.COMPLETED),
    CANCEL(BookingActorContext.CUSTOMER, BookingStatus.CONFIRMED, BookingStatus.CANCELLED),
    PROVIDER_CANCEL(BookingActorContext.PROVIDER, BookingStatus.CONFIRMED, BookingStatus.CANCELLED);

    companion object {
        fun availableFor(actor: BookingActorContext, status: BookingStatus): List<BookingAction> =
            entries.filter { it.actor == actor && it.fromStatus == status }
    }
}

data class Booking(
    val id: UUID,
    val requestId: UUID,
    val proposalId: UUID,
    val customerId: UUID,
    val providerId: UUID,
    val scheduledStart: Instant,
    val scheduledEnd: Instant,
    val agreedPrice: BigDecimal,
    val currency: String,
    val status: BookingStatus,
    val confirmedAt: Instant,
    val startedAt: Instant? = null,
    val providerReportedCompleteAt: Instant? = null,
    val completedAt: Instant? = null,
    val cancelledAt: Instant? = null,
    val cancellationActorId: UUID? = null,
    val cancellationReason: String? = null,
    val participantDeleted: Boolean = false,
) {
    fun start(now: Instant) = transition(BookingAction.START) { copy(status = it, startedAt = now) }

    fun reportComplete(now: Instant) =
        transition(BookingAction.REPORT_COMPLETE) { copy(status = it, providerReportedCompleteAt = now) }

    fun confirmCompletion(now: Instant) = transition(BookingAction.CONFIRM_COMPLETION) { copy(status = it, completedAt = now) }

    fun cancel(actorId: UUID, reason: String?, now: Instant, action: BookingAction = BookingAction.CANCEL) = transition(action) {
        copy(status = it, cancelledAt = now, cancellationActorId = actorId, cancellationReason = reason)
    }

    private inline fun transition(action: BookingAction, update: (BookingStatus) -> Booking): BookingTransition = when (status) {
        action.targetStatus -> BookingTransition(this, null)
        action.fromStatus -> BookingTransition(update(action.targetStatus), status)
        else -> throw BookingInvalidTransitionException(status, action.targetStatus)
    }

    fun openReview() = when (status) {
        BookingStatus.UNDER_REVIEW -> BookingTransition(this, null)
        BookingStatus.CONFIRMED, BookingStatus.IN_PROGRESS, BookingStatus.COMPLETION_PENDING, BookingStatus.COMPLETED ->
            BookingTransition(copy(status = BookingStatus.UNDER_REVIEW), status)
        else -> throw BookingInvalidTransitionException(status, BookingStatus.UNDER_REVIEW)
    }

    fun resolveReview(previousStatus: BookingStatus): BookingTransition {
        if (status != BookingStatus.UNDER_REVIEW) return BookingTransition(this, null)
        if (previousStatus !in setOf(BookingStatus.CONFIRMED, BookingStatus.IN_PROGRESS, BookingStatus.COMPLETION_PENDING, BookingStatus.COMPLETED)) {
            throw BookingReviewHistoryInvalidException()
        }
        return BookingTransition(copy(status = previousStatus), BookingStatus.UNDER_REVIEW)
    }
}

data class BookingTransition(val booking: Booking, val fromStatus: BookingStatus?) {
    val changed: Boolean get() = fromStatus != null
}

data class BookingStatusHistory(
    val id: UUID,
    val bookingId: UUID,
    val fromStatus: BookingStatus?,
    val toStatus: BookingStatus,
    val actorAccountId: UUID,
    val actorContext: BookingActorContext,
    val occurredAt: Instant,
    val reason: String?,
)

data class BookingSession(val scheduledStart: Instant, val scheduledEnd: Instant)

interface BookingStore {
    fun save(booking: Booking): Booking
    fun saveAdditionalSessions(bookingId: UUID, sessions: List<BookingSession>)
    fun replaceAdditionalSessions(bookingId: UUID, sessions: List<BookingSession>)
    fun findAdditionalSessions(bookingId: UUID): List<BookingSession>
    fun findById(id: UUID): Booking?
    fun findByIdForUpdate(id: UUID): Booking?
    fun findByRequestId(requestId: UUID): Booking?
    fun findByProposalId(proposalId: UUID): Booking?
    fun findByCustomerId(customerId: UUID, status: BookingStatus?, page: Int, size: Int): PageSlice<Booking>
    fun findByProviderId(providerId: UUID, status: BookingStatus?, page: Int, size: Int): PageSlice<Booking>
    fun findCurrentByProviderId(providerId: UUID, statuses: Set<BookingStatus>, page: Int, size: Int): PageSlice<Booking>
    fun existsBlockingConflict(providerId: UUID, start: Instant, end: Instant, excludingBookingId: UUID? = null): Boolean
}

interface BookingStatusHistoryStore {
    fun save(history: BookingStatusHistory): BookingStatusHistory
    fun findByBookingId(bookingId: UUID): List<BookingStatusHistory>
}

data class BookingSelection(
    val proposalId: UUID,
    val requestId: UUID,
    val customerId: UUID,
    val providerId: UUID,
    val proposedPrice: BigDecimal,
    val requestStatus: String,
    val proposalStatus: String,
    val weeklyOccurrences: Int,
)

data class BookingRequestSnapshot(
    val requestId: UUID,
    val generalArea: String,
    val exactLocation: String?,
    val description: String,
    val categoryId: UUID,
    val title: String,
    val locationUrl: String?,
)

interface BookingSelectionPort {
    fun lockForAcceptance(customerId: UUID, proposalId: UUID): BookingSelection
    fun finalizeSelection(selection: BookingSelection, bookingId: UUID, occurredAt: Instant)
    fun requestSnapshot(requestId: UUID): BookingRequestSnapshot
}

open class BookingException(val code: String, message: String) : RuntimeException(message)
class ProposalNotAcceptableException : BookingException("PROPOSAL_NOT_ACCEPTABLE", "Proposal cannot be accepted")
class RequestAlreadyHasBookingException : BookingException("REQUEST_ALREADY_HAS_BOOKING", "Service request already has a Booking")
class BookingScheduleInvalidException : BookingException("BOOKING_SCHEDULE_INVALID", "Booking start must be before end")
class BookingRecurrenceInvalidException(message: String) : BookingException("BOOKING_RECURRENCE_INVALID", message)
class ProviderNotAvailableException : BookingException("PROVIDER_NOT_AVAILABLE", "Provider is not available for the requested interval")
class BookingScheduleConflictException : BookingException("BOOKING_SCHEDULE_CONFLICT", "Provider already has a blocking Booking in this interval")
class BookingNotFoundException : BookingException("BOOKING_NOT_FOUND", "Booking was not found")
class BookingUnavailableException : BookingException("BOOKING_UNAVAILABLE", "Booking no longer available")
class BookingNotOwnedException : BookingException("BOOKING_NOT_OWNED", "Booking is not accessible to this account")
class BookingInvalidTransitionException(from: BookingStatus, to: BookingStatus) :
    BookingException("BOOKING_INVALID_TRANSITION", "Booking cannot transition from $from to $to")
class BookingReviewHistoryInvalidException : BookingException("BOOKING_REVIEW_HISTORY_INVALID", "The booking's previous status is missing from its review history; an administrator must investigate before resolving it")
class BookingActorInactiveException : BookingException("BOOKING_ACTOR_INACTIVE", "The account cannot perform Booking lifecycle actions")
class BookingCancellationReasonInvalidException(message: String = "Cancellation reason must contain at most 500 characters") :
    BookingException("BOOKING_CANCELLATION_REASON_INVALID", message)
