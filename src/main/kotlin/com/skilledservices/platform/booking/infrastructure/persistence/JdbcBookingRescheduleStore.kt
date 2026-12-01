package com.skilledservices.platform.booking.infrastructure.persistence

import com.skilledservices.platform.booking.domain.*
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.jdbc.core.RowMapper
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate
import org.springframework.stereotype.Repository
import java.time.Instant
import java.time.ZoneOffset
import java.util.UUID

@Repository
class JdbcBookingRescheduleStore(private val jdbc: JdbcTemplate) : BookingRescheduleStore {
    private val namedJdbc = NamedParameterJdbcTemplate(jdbc)
    private val rowMapper = RowMapper { row, _ ->
        BookingReschedule(
            row.getObject("id", UUID::class.java), row.getObject("booking_id", UUID::class.java),
            BookingActorContext.valueOf(row.getString("proposed_by")),
            row.getTimestamp("proposed_start").toInstant(), row.getTimestamp("proposed_end").toInstant(),
            row.getString("reason"), BookingRescheduleStatus.valueOf(row.getString("status")),
            row.getTimestamp("created_at").toInstant(), row.getTimestamp("expires_at").toInstant(),
            row.getTimestamp("decided_at")?.toInstant(),
        )
    }

    override fun latest(bookingId: UUID): BookingReschedule? = jdbc.query(
        "select * from booking_reschedules where booking_id = ? order by created_at desc, id desc limit 1",
        rowMapper, bookingId,
    ).firstOrNull()

    override fun latestForBookings(bookingIds: Set<UUID>): Map<UUID, BookingReschedule> {
        if (bookingIds.isEmpty()) return emptyMap()
        return namedJdbc.query(
            """select distinct on (booking_id) * from booking_reschedules where booking_id in (:ids)
               order by booking_id, created_at desc, id desc""".trimIndent(),
            mapOf("ids" to bookingIds), rowMapper,
        ).associateBy { it.bookingId }
    }

    override fun find(bookingId: UUID, id: UUID): BookingReschedule? =
        jdbc.query("select * from booking_reschedules where booking_id = ? and id = ?", rowMapper, bookingId, id).firstOrNull()

    override fun insert(proposal: BookingReschedule) {
        with(proposal) {
            jdbc.update(
                """insert into booking_reschedules
                   (id, booking_id, proposed_by, proposed_start, proposed_end, reason, status, created_at, expires_at)
                   values (?, ?, ?, ?, ?, ?, 'PENDING', ?, ?)""".trimIndent(),
                id, bookingId, proposedBy.name, proposedStart.atOffset(ZoneOffset.UTC), proposedEnd.atOffset(ZoneOffset.UTC),
                reason, createdAt.atOffset(ZoneOffset.UTC), expiresAt.atOffset(ZoneOffset.UTC),
            )
        }
    }

    override fun decide(id: UUID, status: BookingRescheduleStatus, at: Instant) {
        jdbc.update("update booking_reschedules set status = ?, decided_at = ? where id = ? and status = 'PENDING'",
            status.name, at.atOffset(ZoneOffset.UTC), id)
    }

    override fun expirePending(bookingId: UUID, now: Instant) {
        jdbc.update(
            "update booking_reschedules set status = 'EXPIRED', decided_at = least(expires_at, ?) where booking_id = ? and status = 'PENDING'",
            now.atOffset(ZoneOffset.UTC), bookingId,
        )
    }
}
