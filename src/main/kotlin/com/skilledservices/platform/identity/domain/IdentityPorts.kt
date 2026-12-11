package com.skilledservices.platform.identity.domain

import java.time.Instant
import java.time.Duration
import java.util.UUID

interface AccountStore {
    fun existsByEmail(email: String): Boolean
    fun existsByPhone(phone: String): Boolean
    fun findByEmail(email: String): Account?
    fun findByEmailForUpdate(email: String): Account? = findByEmail(email)
    fun findByPhone(phone: String): Account?
    fun findByPhoneForUpdate(phone: String): Account? = findByPhone(phone)
    fun findById(id: UUID): Account?
    fun findByIdForUpdate(id: UUID): Account? = findById(id)
    fun findStatuses(ids: Set<UUID>): Map<UUID, AccountStatus> =
        ids.mapNotNull { id -> findById(id)?.let { id to it.status } }.toMap()
    // Active accounts with no gender still appear in the result with a null value.
    fun findActiveGenders(ids: Set<UUID>): Map<UUID, AccountGender?> =
        ids.mapNotNull { id -> findById(id)?.takeIf { it.status == AccountStatus.ACTIVE }?.let { id to it.gender } }.toMap()
    fun save(account: Account): Account
}

/** Serializes privilege and status changes across backend instances, within the caller's transaction. */
interface AccountAdministrationGuard {
    fun lock()
    fun isCurrentAccount(accountId: UUID): Boolean
    fun countOtherActiveAdmins(accountId: UUID): Long
}

interface ExternalIdentityStore {
    fun findByProviderAndSubject(provider: ExternalIdentityProvider, subject: String): ExternalIdentity?
    fun findByAccountAndProvider(accountId: UUID, provider: ExternalIdentityProvider): ExternalIdentity?
    fun save(identity: ExternalIdentity): ExternalIdentity
}

interface RefreshSessionStore {
    fun save(session: RefreshSession): RefreshSession
    fun findByIdForUpdate(id: UUID): RefreshSession?
    fun revokeAllForAccount(accountId: UUID, revokedAt: Instant): Int
}

interface PasswordHashPort {
    fun hash(rawPassword: String): String
    fun matches(rawPassword: String, encodedPassword: String): Boolean
}

fun interface AccessTokenPort {
    fun issue(account: Account, sessionId: UUID, issuedAt: Instant): IssuedAccessToken
}

interface SessionPolicy {
    val refreshTokenTtl: Duration
}

data class IssuedAccessToken(
    val value: String,
    val expiresAt: Instant,
)

/**
 * Boundary for a future email/SMS provider. The identity slice intentionally does not fake delivery.
 */
interface ContactVerificationDeliveryPort {
    fun sendEmailOwnershipChallenge(accountId: UUID, email: String, challenge: String)
    fun sendPhoneOwnershipChallenge(accountId: UUID, phone: String, challenge: String)
}
