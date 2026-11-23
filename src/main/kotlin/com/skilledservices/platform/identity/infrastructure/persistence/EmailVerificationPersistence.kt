package com.skilledservices.platform.identity.infrastructure.persistence

import com.skilledservices.platform.identity.domain.EmailVerificationChallenge
import com.skilledservices.platform.identity.domain.EmailVerificationChallengeStore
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
@Table(name = "email_verification_challenges")
class EmailVerificationChallengeEntity(
    @Id var id: UUID,
    @Column(name = "account_id", nullable = false) var accountId: UUID,
    @Column(nullable = false, length = 320) var email: String,
    @Column(name = "token_hash", nullable = false, length = 64) var tokenHash: String,
    @Column(name = "created_at", nullable = false) var createdAt: Instant,
    @Column(name = "expires_at", nullable = false) var expiresAt: Instant,
    @Column(name = "used_at") var usedAt: Instant?,
    @Column(name = "invalidated_at") var invalidatedAt: Instant?,
    @Column(name = "otp_attempt_count") var otpAttemptCount: Int?,
)

interface EmailVerificationChallengeJpaRepository : JpaRepository<EmailVerificationChallengeEntity, UUID> {
    @Query("select c.accountId from EmailVerificationChallengeEntity c where c.id = :id")
    fun findAccountId(@Param("id") id: UUID): UUID?

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select c from EmailVerificationChallengeEntity c where c.id = :id")
    fun findByIdForUpdate(@Param("id") id: UUID): EmailVerificationChallengeEntity?

    fun findTopByAccountIdAndEmailOrderByCreatedAtDesc(accountId: UUID, email: String): EmailVerificationChallengeEntity?
    fun countByAccountIdAndCreatedAtGreaterThanEqual(accountId: UUID, since: Instant): Long
    fun countByEmailAndCreatedAtGreaterThanEqual(email: String, since: Instant): Long

    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query(
        """
        update EmailVerificationChallengeEntity c
           set c.invalidatedAt = :at
         where c.accountId = :accountId
           and c.usedAt is null
           and c.invalidatedAt is null
        """,
    )
    fun invalidateOpen(@Param("accountId") accountId: UUID, @Param("at") at: Instant): Int
}

@Repository
class JpaEmailVerificationChallengeStore(
    private val repository: EmailVerificationChallengeJpaRepository,
) : EmailVerificationChallengeStore {
    override fun save(challenge: EmailVerificationChallenge) = repository.save(challenge.toEntity()).toDomain()
    override fun findAccountId(id: UUID) = repository.findAccountId(id)
    override fun findByIdForUpdate(id: UUID) = repository.findByIdForUpdate(id)?.toDomain()
    override fun findLatest(accountId: UUID, email: String) =
        repository.findTopByAccountIdAndEmailOrderByCreatedAtDesc(accountId, email)?.toDomain()
    override fun countCreatedForAccountSince(accountId: UUID, since: Instant) =
        repository.countByAccountIdAndCreatedAtGreaterThanEqual(accountId, since)
    override fun countCreatedForEmailSince(email: String, since: Instant) =
        repository.countByEmailAndCreatedAtGreaterThanEqual(email, since)
    override fun invalidateOpen(accountId: UUID, invalidatedAt: Instant) = repository.invalidateOpen(accountId, invalidatedAt)
}

private fun EmailVerificationChallengeEntity.toDomain() = EmailVerificationChallenge(
    id, accountId, email, tokenHash, createdAt, expiresAt, usedAt, invalidatedAt, otpAttemptCount,
)

private fun EmailVerificationChallenge.toEntity() = EmailVerificationChallengeEntity(
    id, accountId, email, tokenHash, createdAt, expiresAt, usedAt, invalidatedAt, otpAttemptCount,
)
