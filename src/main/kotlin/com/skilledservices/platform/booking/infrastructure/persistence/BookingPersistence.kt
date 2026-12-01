package com.skilledservices.platform.booking.infrastructure.persistence

import com.skilledservices.platform.booking.domain.*
import com.skilledservices.platform.shared.pagination.PageSlice
import jakarta.persistence.*
import org.hibernate.annotations.Formula
import org.springframework.data.domain.Page
import org.springframework.data.domain.PageRequest
import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.Query
import org.springframework.data.jpa.repository.Lock
import org.springframework.data.repository.query.Param
import org.springframework.jdbc.core.JdbcTemplate
import java.time.OffsetDateTime
import java.time.ZoneOffset
import org.springframework.stereotype.Repository
import java.math.BigDecimal
import java.time.Instant
import java.util.UUID

@Entity
@Table(name = "bookings")
class BookingEntity(
    @Id var id: UUID,
    @Column(name = "request_id", nullable = false) var requestId: UUID,
    @Column(name = "proposal_id", nullable = false) var proposalId: UUID,
    @Column(name = "customer_id", nullable = false) var customerId: UUID,
    @Column(name = "provider_id", nullable = false) var providerId: UUID,
    @Column(name = "scheduled_start", nullable = false) var scheduledStart: Instant,
    @Column(name = "scheduled_end", nullable = false) var scheduledEnd: Instant,
    @Column(name = "agreed_price", nullable = false, precision = 12, scale = 2) var agreedPrice: BigDecimal,
    @Column(nullable = false, length = 3) var currency: String,
    @Enumerated(EnumType.STRING) @Column(nullable = false, length = 32) var status: BookingStatus,
    @Column(name = "confirmed_at", nullable = false) var confirmedAt: Instant,
    @Column(name = "started_at") var startedAt: Instant?,
    @Column(name = "provider_reported_complete_at") var providerReportedCompleteAt: Instant?,
    @Column(name = "completed_at") var completedAt: Instant?,
    @Column(name = "cancelled_at") var cancelledAt: Instant?,
    @Column(name = "cancellation_actor_id") var cancellationActorId: UUID?,
    @Column(name = "cancellation_reason", length = 500) var cancellationReason: String?,
    @Formula("exists (select 1 from accounts a where a.id in (customer_id, provider_id) and a.history_only)")
    var participantDeleted: Boolean = false,
)

@Entity
@Table(name = "booking_status_history")
class BookingStatusHistoryEntity(
    @Id var id: UUID,
    @Column(name = "booking_id", nullable = false) var bookingId: UUID,
    @Enumerated(EnumType.STRING) @Column(name = "from_status", length = 32) var fromStatus: BookingStatus?,
    @Enumerated(EnumType.STRING) @Column(name = "to_status", nullable = false, length = 32) var toStatus: BookingStatus,
    @Column(name = "actor_account_id", nullable = false) var actorAccountId: UUID,
    @Enumerated(EnumType.STRING) @Column(name = "actor_context", nullable = false, length = 32) var actorContext: BookingActorContext,
    @Column(name = "occurred_at", nullable = false) var occurredAt: Instant,
    @Column(length = 500) var reason: String?,
)

interface BookingJpaRepository : JpaRepository<BookingEntity, UUID> {
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select b from BookingEntity b where b.id = :id")
    fun findByIdForUpdate(@Param("id") id: UUID): BookingEntity?
    fun findByRequestId(requestId: UUID): BookingEntity?
    fun findByProposalId(proposalId: UUID): BookingEntity?
    @Query("select b from BookingEntity b where b.customerId = :customerId and b.status in :statuses and b.participantDeleted = false order by b.confirmedAt desc, b.id desc")
    fun findCustomerBookings(@Param("customerId") customerId: UUID, @Param("statuses") statuses: Set<BookingStatus>,
        pageable: org.springframework.data.domain.Pageable): Page<BookingEntity>

    @Query("select b from BookingEntity b where b.providerId = :providerId and b.status in :statuses and b.participantDeleted = false order by b.confirmedAt desc, b.id desc")
    fun findProviderBookings(@Param("providerId") providerId: UUID, @Param("statuses") statuses: Set<BookingStatus>,
        pageable: org.springframework.data.domain.Pageable): Page<BookingEntity>

    @Query("select b from BookingEntity b where b.providerId = :providerId and b.status in :statuses and b.participantDeleted = false order by b.scheduledStart asc, b.id asc")
    fun findCurrentProviderBookings(@Param("providerId") providerId: UUID, @Param("statuses") statuses: Set<BookingStatus>,
        pageable: org.springframework.data.domain.Pageable): Page<BookingEntity>
    @Query("select (count(b) > 0) from BookingEntity b where b.providerId = :providerId and b.participantDeleted = false and b.status <> com.skilledservices.platform.booking.domain.BookingStatus.CANCELLED and b.id is distinct from :excluded and b.scheduledStart < :end and b.scheduledEnd > :start")
    fun existsConflict(@Param("providerId") providerId: UUID, @Param("start") start: Instant, @Param("end") end: Instant, @Param("excluded") excluded: UUID?): Boolean
}

interface BookingStatusHistoryJpaRepository : JpaRepository<BookingStatusHistoryEntity, UUID> {
    fun findAllByBookingIdOrderByOccurredAtAscIdAsc(bookingId: UUID): List<BookingStatusHistoryEntity>
}

@Repository
class JpaBookingStore(private val repository: BookingJpaRepository, private val jdbc: JdbcTemplate) : BookingStore {
    private val allStatuses = BookingStatus.entries.toSet()
    override fun save(booking: Booking) = repository.saveAndFlush(booking.toEntity()).toDomain()
    override fun saveAdditionalSessions(bookingId: UUID, sessions: List<BookingSession>) {
        if (sessions.isEmpty()) return
        jdbc.batchUpdate("insert into booking_sessions (booking_id, scheduled_start, scheduled_end) values (?, ?, ?)",
            sessions.map { arrayOf<Any>(bookingId, it.scheduledStart.atOffset(ZoneOffset.UTC), it.scheduledEnd.atOffset(ZoneOffset.UTC)) })
    }
    override fun replaceAdditionalSessions(bookingId: UUID, sessions: List<BookingSession>) {
        jdbc.update("delete from booking_sessions where booking_id = ?", bookingId)
        saveAdditionalSessions(bookingId, sessions)
    }
    override fun findAdditionalSessions(bookingId: UUID): List<BookingSession> = jdbc.query(
        "select scheduled_start, scheduled_end from booking_sessions where booking_id = ? order by scheduled_start",
        { rs, _ -> BookingSession(rs.getObject("scheduled_start", OffsetDateTime::class.java).toInstant(),
            rs.getObject("scheduled_end", OffsetDateTime::class.java).toInstant()) }, bookingId,
    )
    override fun findById(id: UUID) = repository.findById(id).orElse(null)?.toDomain()
    override fun findByIdForUpdate(id: UUID) = repository.findByIdForUpdate(id)?.toDomain()
    override fun findByRequestId(requestId: UUID) = repository.findByRequestId(requestId)?.toDomain()
    override fun findByProposalId(proposalId: UUID) = repository.findByProposalId(proposalId)?.toDomain()
    override fun findByCustomerId(customerId: UUID, status: BookingStatus?, page: Int, size: Int): PageSlice<Booking> {
        val pageable = PageRequest.of(page, size)
        val result = repository.findCustomerBookings(customerId, status?.let(::setOf) ?: allStatuses, pageable)
        return PageSlice(result.content.map { it.toDomain() }, result.totalElements)
    }
    override fun findByProviderId(providerId: UUID, status: BookingStatus?, page: Int, size: Int): PageSlice<Booking> {
        val pageable = PageRequest.of(page, size)
        val result = repository.findProviderBookings(providerId, status?.let(::setOf) ?: allStatuses, pageable)
        return PageSlice(result.content.map { it.toDomain() }, result.totalElements)
    }
    override fun existsBlockingConflict(providerId: UUID, start: Instant, end: Instant, excludingBookingId: UUID?): Boolean =
        repository.existsConflict(providerId, start, end, excludingBookingId) || jdbc.queryForObject(
            """select exists(select 1 from booking_sessions s join bookings b on b.id = s.booking_id
               where b.provider_id = ? and b.status <> 'CANCELLED' and s.scheduled_start < ? and s.scheduled_end > ?
                 and b.id is distinct from ?
                 and not exists (select 1 from accounts a where a.id in (b.customer_id, b.provider_id) and a.history_only))""".trimIndent(),
            Boolean::class.java, providerId, end.atOffset(ZoneOffset.UTC), start.atOffset(ZoneOffset.UTC), excludingBookingId,
        ) == true

    override fun findCurrentByProviderId(providerId: UUID, statuses: Set<BookingStatus>, page: Int, size: Int): PageSlice<Booking> {
        if (statuses.isEmpty()) return PageSlice(emptyList(), 0)
        val result = repository.findCurrentProviderBookings(providerId, statuses, PageRequest.of(page, size))
        return PageSlice(result.content.map { it.toDomain() }, result.totalElements)
    }
}

@Repository
class JpaBookingStatusHistoryStore(private val repository: BookingStatusHistoryJpaRepository) : BookingStatusHistoryStore {
    override fun save(history: BookingStatusHistory) = repository.save(history.toEntity()).toDomain()
    override fun findByBookingId(bookingId: UUID) = repository.findAllByBookingIdOrderByOccurredAtAscIdAsc(bookingId).map { it.toDomain() }
}

private fun BookingEntity.toDomain() = Booking(id, requestId, proposalId, customerId, providerId, scheduledStart, scheduledEnd, agreedPrice, currency, status,
    confirmedAt, startedAt, providerReportedCompleteAt, completedAt, cancelledAt, cancellationActorId, cancellationReason, participantDeleted)
private fun Booking.toEntity() = BookingEntity(id, requestId, proposalId, customerId, providerId, scheduledStart, scheduledEnd, agreedPrice, currency, status,
    confirmedAt, startedAt, providerReportedCompleteAt, completedAt, cancelledAt, cancellationActorId, cancellationReason)
private fun BookingStatusHistoryEntity.toDomain() = BookingStatusHistory(id, bookingId, fromStatus, toStatus, actorAccountId, actorContext, occurredAt, reason)
private fun BookingStatusHistory.toEntity() = BookingStatusHistoryEntity(id, bookingId, fromStatus, toStatus, actorAccountId, actorContext, occurredAt, reason)
