package com.skilledservices.platform.booking.domain

import java.time.Instant
import java.util.UUID

enum class BookingRescheduleStatus { PENDING, ACCEPTED, DECLINED, WITHDRAWN, EXPIRED }
enum class BookingRescheduleDecision { ACCEPT, DECLINE, WITHDRAW }

data class BookingReschedule(
    val id: UUID,
    val bookingId: UUID,
    val proposedBy: BookingActorContext,
    val proposedStart: Instant,
    val proposedEnd: Instant,
    val reason: String?,
    val status: BookingRescheduleStatus,
    val createdAt: Instant,
    val expiresAt: Instant,
    val decidedAt: Instant? = null,
) {
    fun at(now: Instant): BookingReschedule =
        if (status == BookingRescheduleStatus.PENDING && !now.isBefore(expiresAt))
            copy(status = BookingRescheduleStatus.EXPIRED, decidedAt = expiresAt)
        else this
}

interface BookingRescheduleStore {
    fun latest(bookingId: UUID): BookingReschedule?
    fun latestForBookings(bookingIds: Set<UUID>): Map<UUID, BookingReschedule>
    fun find(bookingId: UUID, id: UUID): BookingReschedule?
    fun insert(proposal: BookingReschedule)
    fun decide(id: UUID, status: BookingRescheduleStatus, at: Instant)
    fun expirePending(bookingId: UUID, now: Instant)
}

class BookingRescheduleInputException(message: String) : BookingException("BOOKING_RESCHEDULE_INVALID", message)
class BookingRescheduleConflictException(message: String) : BookingException("BOOKING_RESCHEDULE_CONFLICT", message)
class BookingRescheduleNotFoundException : BookingException("BOOKING_RESCHEDULE_NOT_FOUND", "Reschedule proposal was not found")
