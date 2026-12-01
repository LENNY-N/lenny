package com.skilledservices.platform.booking.application

import com.skilledservices.platform.booking.domain.*
import com.skilledservices.platform.identity.application.IdentityAccountQuery
import com.skilledservices.platform.identity.domain.AccountStatus
import com.skilledservices.platform.marketplace.domain.ServiceCategory
import com.skilledservices.platform.marketplace.domain.ServiceCategoryStore
import com.skilledservices.platform.marketplace.domain.supportsWeeklySessions
import com.skilledservices.platform.profiles.application.*
import com.skilledservices.platform.profiles.domain.CustomerProfileStore
import com.skilledservices.platform.shared.api.PageResponse
import com.skilledservices.platform.shared.pagination.PageSlice
import com.skilledservices.platform.shared.events.PlatformNotification
import com.skilledservices.platform.shared.events.PlatformNotificationPort
import org.springframework.dao.DataIntegrityViolationException
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.time.*
import java.util.UUID

data class ConfirmBookingCommand(val scheduledStart: OffsetDateTime, val scheduledEnd: OffsetDateTime? = null, val weeklyOccurrences: Int? = null)
data class CancelBookingCommand(val reason: String?)
data class BookingDetails(val booking: Booking, val request: BookingRequestSnapshot, val customerPhone: String?, val history: List<BookingStatusHistory>,
    val sessions: List<BookingSession>, val customerName: String? = null, val category: ServiceCategory? = null, val parentCategory: ServiceCategory? = null)

interface ProviderBookingAvailabilityQuery {
    fun hasBlockingConflict(providerId: UUID, start: Instant, end: Instant): Boolean
}

interface BookingDisputePort {
    fun openDispute(actorId: UUID, bookingId: UUID, supportCaseId: UUID)
}

data class BookingFeedbackContext(
    val bookingId: UUID,
    val customerId: UUID,
    val providerId: UUID,
    val status: BookingStatus,
    val participantDeleted: Boolean,
)

interface BookingFeedbackQuery {
    fun context(bookingId: UUID): BookingFeedbackContext?
}

@Service
class BookingService(
    private val bookings: BookingStore,
    private val history: BookingStatusHistoryStore,
    private val selections: BookingSelectionPort,
    private val schedules: ProviderScheduleAccess,
    private val customers: CustomerEligibilityService,
    private val customerProfiles: CustomerProfileStore,
    private val categories: ServiceCategoryStore,
    private val providers: ProviderEligibilityService,
    private val identity: IdentityAccountQuery,
    private val notifications: PlatformNotificationPort,
    private val clock: Clock,
) : ProviderBookingAvailabilityQuery, BookingDisputePort, BookingFeedbackQuery {
    @Transactional
    fun confirm(customerId: UUID, proposalId: UUID, command: ConfirmBookingCommand): BookingDetails {
        val start = command.scheduledStart.toInstant()
        val end = command.scheduledEnd?.toInstant() ?: start.plus(defaultReservationDuration)
        if (!start.isBefore(end)) throw BookingScheduleInvalidException()
        if (identity.accountStatus(customerId) != AccountStatus.ACTIVE || !customers.canCreateMarketplaceRequest(customerId)) throw BookingNotOwnedException()
        bookings.findByProposalId(proposalId)?.takeIf { it.customerId == customerId }?.let(::ensureAvailable)
        val selection = selections.lockForAcceptance(customerId, proposalId)
        val occurrences = selection.weeklyOccurrences
        if (command.weeklyOccurrences != null && command.weeklyOccurrences != occurrences) {
            throw BookingRecurrenceInvalidException("weeklyOccurrences must match the accepted proposal")
        }
        bookings.findByRequestId(selection.requestId)?.let { existing ->
            if (existing.proposalId == proposalId) return details(existing)
            throw RequestAlreadyHasBookingException()
        }
        if (selection.proposalStatus != "PENDING" || selection.requestStatus != "OPEN") throw ProposalNotAcceptableException()
        if (occurrences > 1 && !categories.supportsWeeklySessions(selections.requestSnapshot(selection.requestId).categoryId)) {
            throw BookingRecurrenceInvalidException("Weekly scheduling is available for tutoring and house cleaning")
        }
        if (identity.accountStatus(selection.providerId) != AccountStatus.ACTIVE || !providers.isMarketplaceEligible(selection.providerId)) throw ProviderNotAvailableException()
        val schedule = schedules.lock(selection.providerId) ?: throw ProviderNotAvailableException()
        val sessions = List(occurrences) { index ->
            BookingSession(start.atZone(ADDIS_ABABA).plusWeeks(index.toLong()).toInstant(),
                end.atZone(ADDIS_ABABA).plusWeeks(index.toLong()).toInstant())
        }
        if (!schedule.available || sessions.any { !withinDeclaredAvailability(schedule, it.scheduledStart, it.scheduledEnd) }) {
            throw ProviderNotAvailableException()
        }
        if (sessions.any { bookings.existsBlockingConflict(selection.providerId, it.scheduledStart, it.scheduledEnd) }) {
            throw BookingScheduleConflictException()
        }
        val now = clock.instant()
        val booking = try {
            bookings.save(Booking(UUID.randomUUID(), selection.requestId, selection.proposalId, selection.customerId,
                selection.providerId, start, end, selection.proposedPrice, "ETB", BookingStatus.CONFIRMED, now))
        } catch (_: DataIntegrityViolationException) {
            bookings.findByRequestId(selection.requestId)?.takeIf { it.proposalId == proposalId }?.let { return details(it) }
            throw RequestAlreadyHasBookingException()
        }
        bookings.saveAdditionalSessions(booking.id, sessions.drop(1))
        selections.finalizeSelection(selection, booking.id, now)
        history.save(BookingStatusHistory(UUID.randomUUID(), booking.id, null, BookingStatus.CONFIRMED, customerId, BookingActorContext.CUSTOMER, now, null))
        notifications.publish(PlatformNotification(booking.providerId, "BOOKING_CONFIRMED", "Booking confirmed",
            if (sessions.size == 1) "A customer confirmed your proposal." else "A customer confirmed ${sessions.size} weekly sessions.",
            "BOOKING", booking.id))
        return details(booking)
    }

    @Transactional(readOnly = true)
    fun listCustomer(customerId: UUID, status: BookingStatus?, page: Int, size: Int): PageResponse<BookingDetails> {
        requirePage(page, size)
        return bookings.findByCustomerId(customerId, status, page, size).map(::details).toPage(page, size)
    }

    @Transactional(readOnly = true)
    fun getCustomer(customerId: UUID, bookingId: UUID): BookingDetails {
        val booking = bookings.findById(bookingId) ?: throw BookingNotFoundException()
        if (booking.customerId != customerId) throw BookingNotOwnedException()
        return details(booking)
    }

    @Transactional(readOnly = true)
    fun listProvider(providerId: UUID, status: BookingStatus?, page: Int, size: Int, current: Boolean = false): PageResponse<BookingDetails> {
        requirePage(page, size)
        val results = if (current) {
            val statuses = if (status == null) currentStatuses else currentStatuses.intersect(setOf(status))
            bookings.findCurrentByProviderId(providerId, statuses, page, size)
        } else {
            bookings.findByProviderId(providerId, status, page, size)
        }
        return results.map { details(it).withProviderCard() }.toPage(page, size)
    }

    @Transactional(readOnly = true)
    fun getProvider(providerId: UUID, bookingId: UUID): BookingDetails {
        val booking = bookings.findById(bookingId) ?: throw BookingNotFoundException()
        if (booking.providerId != providerId) throw BookingNotOwnedException()
        return details(booking).withProviderCard()
    }

    @Transactional
    fun startProvider(providerId: UUID, bookingId: UUID): BookingDetails {
        requireActive(providerId)
        val booking = lockedProviderBooking(providerId, bookingId)
        val transition = booking.start(clock.instant())
        val result = persistTransition(transition, providerId, BookingActorContext.PROVIDER, null)
        if (transition.changed) notifications.publish(PlatformNotification(booking.customerId, "BOOKING_STARTED", "Service started",
            "Your provider started the booked service.", "BOOKING", booking.id))
        return result.withProviderCard()
    }

    @Transactional
    fun reportComplete(providerId: UUID, bookingId: UUID): BookingDetails {
        requireActive(providerId)
        val booking = lockedProviderBooking(providerId, bookingId)
        val transition = booking.reportComplete(clock.instant())
        val result = persistTransition(transition, providerId, BookingActorContext.PROVIDER, null)
        if (transition.changed) notifications.publish(PlatformNotification(booking.customerId, "COMPLETION_REPORTED", "Completion reported",
            "Your provider reported the service complete.", "BOOKING", booking.id))
        return result.withProviderCard()
    }

    @Transactional
    fun confirmCompletion(customerId: UUID, bookingId: UUID): BookingDetails {
        requireActive(customerId)
        val booking = lockedCustomerBooking(customerId, bookingId)
        val transition = booking.confirmCompletion(clock.instant())
        val result = persistTransition(transition, customerId, BookingActorContext.CUSTOMER, null)
        if (transition.changed) notifications.publish(PlatformNotification(booking.providerId, "COMPLETION_CONFIRMED", "Completion confirmed",
            "The customer confirmed service completion.", "BOOKING", booking.id))
        return result
    }

    @Transactional
    fun cancelCustomer(customerId: UUID, bookingId: UUID, command: CancelBookingCommand): BookingDetails {
        requireActive(customerId)
        val reason = command.reason?.trim()?.takeIf { it.isNotEmpty() }
        if (reason != null && reason.length > 500) throw BookingCancellationReasonInvalidException()
        val booking = lockedCustomerBooking(customerId, bookingId)
        val transition = booking.cancel(customerId, reason, clock.instant())
        val result = persistTransition(transition, customerId, BookingActorContext.CUSTOMER, reason)
        if (transition.changed) notifications.publish(PlatformNotification(booking.providerId, "BOOKING_CANCELLED", "Booking cancelled",
            "The customer cancelled a confirmed Booking.", "BOOKING", booking.id))
        return result
    }

    @Transactional(readOnly = true)
    override fun hasBlockingConflict(providerId: UUID, start: Instant, end: Instant) = bookings.existsBlockingConflict(providerId, start, end)

    @Transactional(readOnly = true)
    override fun context(bookingId: UUID) = bookings.findById(bookingId)?.let {
        BookingFeedbackContext(it.id, it.customerId, it.providerId, it.status, it.participantDeleted)
    }

    @Transactional
    override fun openDispute(actorId: UUID, bookingId: UUID, supportCaseId: UUID) {
        requireActive(actorId)
        val booking = bookings.findByIdForUpdate(bookingId) ?: throw BookingNotFoundException()
        val context = when (actorId) {
            booking.customerId -> BookingActorContext.CUSTOMER
            booking.providerId -> BookingActorContext.PROVIDER
            else -> throw BookingNotOwnedException()
        }
        ensureAvailable(booking)
        val transition = booking.openReview()
        persistTransition(transition, actorId, context, "Support case $supportCaseId")
        val recipient = if (actorId == booking.customerId) booking.providerId else booking.customerId
        if (transition.changed) notifications.publish(PlatformNotification(recipient, "BOOKING_UNDER_REVIEW", "Booking under review",
            "A dispute moved this Booking under review.", "BOOKING", booking.id))
    }

    private fun details(booking: Booking): BookingDetails {
        ensureAvailable(booking)
        return BookingDetails(
            booking, selections.requestSnapshot(booking.requestId), identity.accountPhone(booking.customerId), history.findByBookingId(booking.id),
            listOf(BookingSession(booking.scheduledStart, booking.scheduledEnd)) + bookings.findAdditionalSessions(booking.id),
        )
    }

    private fun ensureAvailable(booking: Booking) {
        if (booking.participantDeleted) throw BookingUnavailableException()
    }


    private fun BookingDetails.withProviderCard(): BookingDetails {
        val category = categories.findById(request.categoryId)
        return copy(
            customerName = customerProfiles.findByAccountId(booking.customerId)?.fullName?.takeIf { it.isNotBlank() },
            category = category,
            parentCategory = category?.parentId?.let(categories::findById),
        )
    }

    private fun lockedProviderBooking(providerId: UUID, bookingId: UUID): Booking {
        val booking = bookings.findByIdForUpdate(bookingId) ?: throw BookingNotFoundException()
        if (booking.providerId != providerId) throw BookingNotOwnedException()
        ensureAvailable(booking)
        return booking
    }

    private fun lockedCustomerBooking(customerId: UUID, bookingId: UUID): Booking {
        val booking = bookings.findByIdForUpdate(bookingId) ?: throw BookingNotFoundException()
        if (booking.customerId != customerId) throw BookingNotOwnedException()
        ensureAvailable(booking)
        return booking
    }

    private fun requireActive(accountId: UUID) {
        if (identity.accountStatus(accountId) != AccountStatus.ACTIVE) throw BookingActorInactiveException()
    }

    private fun persistTransition(transition: BookingTransition, actorId: UUID, context: BookingActorContext, reason: String?): BookingDetails {
        if (!transition.changed) return details(transition.booking)
        val saved = bookings.save(transition.booking)
        history.save(BookingStatusHistory(UUID.randomUUID(), saved.id, transition.fromStatus, saved.status, actorId, context, clock.instant(), reason))
        return details(saved)
    }

    private fun withinDeclaredAvailability(schedule: com.skilledservices.platform.profiles.domain.ProviderAvailability, start: Instant, end: Instant): Boolean {
        val localStart = start.atZone(ADDIS_ABABA)
        val localEnd = end.atZone(ADDIS_ABABA)
        if (localStart.toLocalDate() != localEnd.toLocalDate()) return false
        return schedule.ranges.any { it.dayOfWeek == localStart.dayOfWeek && it.startTime <= localStart.toLocalTime() && it.endTime >= localEnd.toLocalTime() }
    }

    private fun requirePage(page: Int, size: Int) {
        if (page < 0 || size !in 1..100) throw BookingScheduleInvalidException()
    }

    companion object {
        internal val ADDIS_ABABA = ZoneId.of("Africa/Addis_Ababa")
        private val defaultReservationDuration = Duration.ofHours(1)
        private val currentStatuses = setOf(BookingStatus.CONFIRMED, BookingStatus.IN_PROGRESS, BookingStatus.COMPLETION_PENDING)
    }
}

private fun <T, R> PageSlice<T>.map(transform: (T) -> R) = PageSlice(items.map(transform), totalItems)
private fun <T> PageSlice<T>.toPage(page: Int, size: Int): PageResponse<T> {
    val pages = if (totalItems == 0L) 0 else ((totalItems + size - 1) / size).toInt()
    return PageResponse(items, page, size, totalItems, pages, page + 1 < pages)
}
