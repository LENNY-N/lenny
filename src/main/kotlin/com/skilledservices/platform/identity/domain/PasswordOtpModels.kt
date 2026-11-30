package com.skilledservices.platform.identity.domain

import java.time.Instant
import java.util.UUID

enum class PasswordOtpChannel { EMAIL, PHONE }
enum class PasswordOtpPurpose { RESET, CHANGE }

data class PasswordOtpChallenge(
    val id: UUID,
    val accountId: UUID,
    val purpose: PasswordOtpPurpose,
    val channel: PasswordOtpChannel,
    val credentialVersion: Int,
    val codeHash: ByteArray,
    val createdAt: Instant,
    val expiresAt: Instant,
    val attempts: Int = 0,
    val usedAt: Instant? = null,
)

interface PasswordOtpStore {
    fun latest(accountId: UUID, purpose: PasswordOtpPurpose): PasswordOtpChallenge?
    fun countSince(accountId: UUID, purpose: PasswordOtpPurpose, since: Instant): Long
    fun insert(challenge: PasswordOtpChallenge)
    fun recordAttempt(id: UUID)
    fun markUsed(id: UUID, now: Instant)
}

fun interface PasswordOtpEmailDelivery {
    fun sendPasswordCode(email: String, code: String)
}

class PasswordOtpInvalidException : IdentityException(
    "The password code is invalid or expired",
    "identity.password_otp_invalid",
)

class PasswordOtpInputException(message: String) : IdentityException(message, "identity.password_otp_invalid_input")

class PasswordOtpBusyException : IdentityException("Try requesting a password code again shortly", "identity.password_otp_busy")
