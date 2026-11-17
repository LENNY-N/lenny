package com.skilledservices.platform.identity.infrastructure.persistence

import com.skilledservices.platform.identity.domain.PhoneOtpChallenge
import com.skilledservices.platform.identity.domain.PhoneOtpChallengeStore
import jakarta.persistence.Column
import jakarta.persistence.Entity
import jakarta.persistence.Id
import jakarta.persistence.LockModeType
import jakarta.persistence.Table
import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.Lock
import org.springframework.data.jpa.repository.Modifying
import org.springframework.data.jpa.repository.Query
import org.springframework.data.repository.query.Param
import org.springframework.stereotype.Repository
import java.time.Instant
import java.util.UUID

@Entity
@Table(name = "phone_otp_challenges")
class PhoneOtpChallengeEntity(
    @Id var id: UUID,
    @Column(name = "account_id", nullable = false) var accountId: UUID,
    @Column(nullable = false, length = 32) var phone: String,
    @Column(name = "otp_hash", nullable = false, length = 64) var otpHash: String,
    @Column(name = "attempt_count", nullable = false) var attemptCount: Int,
    @Column(name = "created_at", nullable = false) var createdAt: Instant,
    @Column(name = "expires_at", nullable = false) var expiresAt: Instant,
    @Column(name = "used_at") var usedAt: Instant?,
    @Column(name = "invalidated_at") var invalidatedAt: Instant?,
)

interface PhoneOtpChallengeJpaRepository : JpaRepository<PhoneOtpChallengeEntity, UUID> {
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select c from PhoneOtpChallengeEntity c where c.id = :id")
    fun findByIdForUpdate(@Param("id") id: UUID): PhoneOtpChallengeEntity?

    fun findTopByAccountIdAndPhoneOrderByCreatedAtDesc(accountId: UUID, phone: String): PhoneOtpChallengeEntity?
    fun countByAccountIdAndCreatedAtGreaterThanEqual(accountId: UUID, since: Instant): Long
    fun countByPhoneAndCreatedAtGreaterThanEqual(phone: String, since: Instant): Long

    @Modifying(clearAutomatically = true)
    @Query(
        """
        update PhoneOtpChallengeEntity c
           set c.invalidatedAt = :at
         where c.accountId = :accountId
           and c.usedAt is null
           and c.invalidatedAt is null
        """,
    )
    fun invalidateOpen(@Param("accountId") accountId: UUID, @Param("at") at: Instant): Int
}

@Repository
class JpaPhoneOtpChallengeStore(private val repository: PhoneOtpChallengeJpaRepository) : PhoneOtpChallengeStore {
    override fun save(challenge: PhoneOtpChallenge) = repository.save(challenge.toEntity()).toDomain()
    override fun findByIdForUpdate(id: UUID) = repository.findByIdForUpdate(id)?.toDomain()
    override fun findLatest(accountId: UUID, phone: String) =
        repository.findTopByAccountIdAndPhoneOrderByCreatedAtDesc(accountId, phone)?.toDomain()
    override fun countCreatedForAccountSince(accountId: UUID, since: Instant) =
        repository.countByAccountIdAndCreatedAtGreaterThanEqual(accountId, since)
    override fun countCreatedForPhoneSince(phone: String, since: Instant) =
        repository.countByPhoneAndCreatedAtGreaterThanEqual(phone, since)
    override fun invalidateOpen(accountId: UUID, invalidatedAt: Instant) = repository.invalidateOpen(accountId, invalidatedAt)
}

private fun PhoneOtpChallengeEntity.toDomain() = PhoneOtpChallenge(
    id, accountId, phone, otpHash, attemptCount, createdAt, expiresAt, usedAt, invalidatedAt,
)

private fun PhoneOtpChallenge.toEntity() = PhoneOtpChallengeEntity(
    id, accountId, phone, otpHash, attemptCount, createdAt, expiresAt, usedAt, invalidatedAt,
)
