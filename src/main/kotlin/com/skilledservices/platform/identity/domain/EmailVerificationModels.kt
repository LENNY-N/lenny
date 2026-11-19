package com.skilledservices.platform.identity.domain

import java.time.Instant
import java.util.UUID

data class EmailVerificationChallenge(
    val id: UUID,
    val accountId: UUID,
    val email: String,
    val tokenHash: String,
    val createdAt: Instant,
    val expiresAt: Instant,
    val usedAt: Instant?,
    val invalidatedAt: Instant?,
)

interface EmailVerificationChallengeStore {
    fun save(challenge: EmailVerificationChallenge): EmailVerificationChallenge
    fun findByIdForUpdate(id: UUID): EmailVerificationChallenge?
    fun findLatest(accountId: UUID, email: String): EmailVerificationChallenge?
    fun countCreatedForAccountSince(accountId: UUID, since: Instant): Long
    fun countCreatedForEmailSince(email: String, since: Instant): Long
    fun invalidateOpen(accountId: UUID, invalidatedAt: Instant): Int
}

fun interface EmailVerificationDeliveryPort {
    fun sendVerificationEmail(email: String, verificationToken: String)
}

open class EmailVerificationException(message: String, code: String) : IdentityException(message, code)
class EmailVerificationInvalidException : EmailVerificationException(
    "The email verification token is invalid",
    "identity.email_verification_invalid",
)
class EmailVerificationExpiredException : EmailVerificationException(
    "The email verification token has expired",
    "identity.email_verification_expired",
)
class EmailVerificationUsedException : EmailVerificationException(
    "The email verification token has already been used",
    "identity.email_verification_used",
)
class EmailAlreadyVerifiedException : EmailVerificationException(
    "The current email is already verified",
    "identity.email_already_verified",
)
class EmailVerificationCooldownException : EmailVerificationException(
    "Wait before requesting another verification email",
    "identity.email_verification_cooldown",
)
class EmailVerificationRateLimitException : EmailVerificationException(
    "The email verification request limit has been reached",
    "identity.email_verification_rate_limit",
)
class EmailVerificationDeliveryUnavailableException : EmailVerificationException(
    "Email verification delivery is unavailable",
    "identity.email_delivery_unavailable",
)
class EmailNotVerifiedException : IdentityException(
    "Verify the account email before logging in",
    "identity.email_not_verified",
)
