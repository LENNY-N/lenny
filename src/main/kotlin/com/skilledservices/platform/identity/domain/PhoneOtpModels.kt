package com.skilledservices.platform.identity.domain

import java.time.Instant
import java.util.UUID

enum class PhoneOtpPurpose { CONTACT_VERIFICATION, AUTHENTICATION }

data class PhoneOtpChallenge(
    val id: UUID,
    val accountId: UUID?,
    val phone: String,
    val otpHash: String,
    val attemptCount: Int,
    val createdAt: Instant,
    val expiresAt: Instant,
    val usedAt: Instant?,
    val invalidatedAt: Instant?,
    val purpose: PhoneOtpPurpose = PhoneOtpPurpose.CONTACT_VERIFICATION,
    val requestFingerprint: String? = null,
    val exchangeTokenHash: String? = null,
    val exchangeExpiresAt: Instant? = null,
    val consumedAt: Instant? = null,
)

interface PhoneOtpChallengeStore {
    fun save(challenge: PhoneOtpChallenge): PhoneOtpChallenge
    fun findByIdForUpdate(id: UUID): PhoneOtpChallenge?
    fun findLatest(accountId: UUID, phone: String): PhoneOtpChallenge?
    fun findLatestForPhone(phone: String, purpose: PhoneOtpPurpose): PhoneOtpChallenge?
    fun countCreatedForAccountSince(accountId: UUID, since: Instant): Long
    fun countCreatedForPhoneSince(phone: String, since: Instant): Long
    fun countCreatedForFingerprintSince(requestFingerprint: String, since: Instant): Long
    fun invalidateOpen(accountId: UUID, invalidatedAt: Instant): Int
    fun invalidateOpenForPhone(phone: String, purpose: PhoneOtpPurpose, invalidatedAt: Instant): Int
}

fun interface PhoneOtpDeliveryPort {
    /** Submit exactly one verification message to the supplied E.164 number. */
    fun send(phone: String, code: String)
    fun sendPasswordCode(phone: String, code: String) = send(phone, code)
}

open class PhoneOtpException(message: String, val otpCode: String) : RuntimeException(message)
class PhoneOtpTargetMismatchException : PhoneOtpException(
    "The requested phone must match the authenticated account's current phone",
    "identity.phone_otp_target_mismatch",
)
class PhoneAlreadyVerifiedException : PhoneOtpException("The current phone is already verified", "identity.phone_already_verified")
class PhoneOtpCooldownException : PhoneOtpException("Wait before requesting another phone verification code", "identity.phone_otp_cooldown")
class PhoneOtpRateLimitException : PhoneOtpException("The phone verification request limit has been reached", "identity.phone_otp_rate_limit")
class PhoneOtpNotFoundException : PhoneOtpException("The phone verification challenge was not found", "identity.phone_otp_not_found")
class PhoneOtpForbiddenException : PhoneOtpException("The phone verification challenge does not belong to this account", "identity.phone_otp_forbidden")
class PhoneOtpExpiredException : PhoneOtpException("The phone verification code has expired", "identity.phone_otp_expired")
class PhoneOtpUsedException : PhoneOtpException("The phone verification code has already been used", "identity.phone_otp_used")
class PhoneOtpInvalidCodeException : PhoneOtpException("The phone verification code is invalid", "identity.phone_otp_invalid")
class PhoneOtpAttemptLimitException : PhoneOtpException("The phone verification attempt limit has been reached", "identity.phone_otp_attempt_limit")
class PhoneOtpGatewayUnavailableException : PhoneOtpException("The SMS gateway is unavailable", "identity.phone_otp_gateway_unavailable")
class PhoneAuthTokenInvalidException : PhoneOtpException("The phone verification token is invalid", "identity.phone_auth_token_invalid")
class PhoneAuthTokenExpiredException : PhoneOtpException("The phone verification token has expired", "identity.phone_auth_token_expired")
class PhoneAuthTokenUsedException : PhoneOtpException("The phone verification token has already been used", "identity.phone_auth_token_used")
