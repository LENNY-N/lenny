package com.skilledservices.platform.identity.application

import com.skilledservices.platform.identity.domain.AccountNotFoundException
import com.skilledservices.platform.identity.domain.AccountStore
import com.skilledservices.platform.identity.domain.PhoneAlreadyVerifiedException
import com.skilledservices.platform.identity.domain.PhoneOtpAttemptLimitException
import com.skilledservices.platform.identity.domain.PhoneOtpChallenge
import com.skilledservices.platform.identity.domain.PhoneOtpChallengeStore
import com.skilledservices.platform.identity.domain.PhoneOtpCooldownException
import com.skilledservices.platform.identity.domain.PhoneOtpDeliveryPort
import com.skilledservices.platform.identity.domain.PhoneOtpExpiredException
import com.skilledservices.platform.identity.domain.PhoneOtpForbiddenException
import com.skilledservices.platform.identity.domain.PhoneOtpInvalidCodeException
import com.skilledservices.platform.identity.domain.PhoneOtpNotFoundException
import com.skilledservices.platform.identity.domain.PhoneOtpPurpose
import com.skilledservices.platform.identity.domain.PhoneOtpRateLimitException
import com.skilledservices.platform.identity.domain.PhoneOtpTargetMismatchException
import com.skilledservices.platform.identity.domain.PhoneOtpUsedException
import com.skilledservices.platform.identity.domain.PhoneAuthTokenExpiredException
import com.skilledservices.platform.identity.domain.PhoneAuthTokenInvalidException
import com.skilledservices.platform.identity.domain.PhoneAuthTokenUsedException
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.security.SecureRandom
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.util.HexFormat
import java.util.Base64
import java.util.UUID
import javax.crypto.Mac
import javax.crypto.SecretKey

data class PhoneOtpRequested(
    val challengeId: UUID,
    val expiresAt: Instant,
    val resendAvailableAt: Instant,
)

data class PhoneAuthVerified(
    val verificationToken: String,
    val expiresAt: Instant,
)

@Service
class PhoneOtpService(
    private val accounts: AccountStore,
    private val challenges: PhoneOtpChallengeStore,
    private val delivery: PhoneOtpDeliveryPort,
    private val secretKey: SecretKey,
    private val clock: Clock,
) : PhoneAuthenticationTokenPort {
    private val secureRandom = SecureRandom()
    private val ttl = Duration.ofMinutes(5)
    private val cooldown = Duration.ofSeconds(60)
    private val window = Duration.ofHours(1)
    private val requestLimit = 5L
    private val maxAttempts = 5
    private val exchangeTtl = Duration.ofMinutes(10)

    @Transactional
    fun request(accountId: UUID, requestedPhone: String): PhoneOtpRequested {
        val account = accounts.findByIdForUpdate(accountId) ?: throw AccountNotFoundException()
        val phone = requestedPhone.trim()
        if (phone != account.phone) throw PhoneOtpTargetMismatchException()
        if (account.phoneVerified) throw PhoneAlreadyVerifiedException()
        val now = clock.instant()
        val latest = challenges.findLatest(accountId, phone)
        if (latest != null && now.isBefore(latest.createdAt.plus(cooldown))) throw PhoneOtpCooldownException()
        val since = now.minus(window)
        if (challenges.countCreatedForAccountSince(accountId, since) >= requestLimit ||
            challenges.countCreatedForPhoneSince(phone, since) >= requestLimit
        ) throw PhoneOtpRateLimitException()

        val challengeId = UUID.randomUUID()
        val code = secureRandom.nextInt(1_000_000).toString().padStart(6, '0')
        val expiresAt = now.plus(ttl)
        challenges.invalidateOpen(accountId, now)
        challenges.save(
            PhoneOtpChallenge(
                id = challengeId,
                accountId = accountId,
                phone = phone,
                otpHash = hash(challengeId, accountId, phone, code),
                attemptCount = 0,
                createdAt = now,
                expiresAt = expiresAt,
                usedAt = null,
                invalidatedAt = null,
            ),
        )
        delivery.send(phone, code)
        return PhoneOtpRequested(challengeId, expiresAt, now.plus(cooldown))
    }

    @Transactional(noRollbackFor = [PhoneOtpInvalidCodeException::class, PhoneOtpAttemptLimitException::class])
    fun verify(accountId: UUID, challengeId: UUID, code: String): AccountContactSnapshot {
        val account = accounts.findByIdForUpdate(accountId) ?: throw AccountNotFoundException()
        val challenge = challenges.findByIdForUpdate(challengeId) ?: throw PhoneOtpNotFoundException()
        if (challenge.accountId != accountId) throw PhoneOtpForbiddenException()
        if (challenge.usedAt != null) throw PhoneOtpUsedException()
        if (challenge.invalidatedAt != null) throw PhoneOtpUsedException()
        val now = clock.instant()
        if (!now.isBefore(challenge.expiresAt)) throw PhoneOtpExpiredException()
        if (challenge.phone != account.phone) throw PhoneOtpTargetMismatchException()
        if (challenge.attemptCount >= maxAttempts) throw PhoneOtpAttemptLimitException()

        val supplied = hash(challenge.id, accountId, challenge.phone, code)
        if (!MessageDigest.isEqual(challenge.otpHash.toByteArray(), supplied.toByteArray())) {
            val attempts = challenge.attemptCount + 1
            challenges.save(challenge.copy(attemptCount = attempts, invalidatedAt = if (attempts >= maxAttempts) now else null))
            if (attempts >= maxAttempts) throw PhoneOtpAttemptLimitException()
            throw PhoneOtpInvalidCodeException()
        }

        challenges.save(challenge.copy(usedAt = now))
        return accounts.save(account.copy(phoneVerified = true, updatedAt = now)).toContactSnapshot()
    }

    @Transactional
    fun requestAuthentication(phoneValue: String, clientFingerprintValue: String): PhoneOtpRequested {
        val phone = phoneValue.trim()
        val clientFingerprint = fingerprint(clientFingerprintValue)
        val now = clock.instant()
        val latest = challenges.findLatestForPhone(phone, PhoneOtpPurpose.AUTHENTICATION)
        if (latest != null && now.isBefore(latest.createdAt.plus(cooldown))) throw PhoneOtpCooldownException()
        val since = now.minus(window)
        if (challenges.countCreatedForPhoneSince(phone, since) >= requestLimit ||
            challenges.countCreatedForFingerprintSince(clientFingerprint, since) >= requestLimit
        ) throw PhoneOtpRateLimitException()

        val challengeId = UUID.randomUUID()
        val code = secureRandom.nextInt(1_000_000).toString().padStart(6, '0')
        val expiresAt = now.plus(ttl)
        challenges.invalidateOpenForPhone(phone, PhoneOtpPurpose.AUTHENTICATION, now)
        challenges.save(
            PhoneOtpChallenge(
                id = challengeId,
                accountId = null,
                phone = phone,
                otpHash = hash(challengeId, null, phone, code),
                attemptCount = 0,
                createdAt = now,
                expiresAt = expiresAt,
                usedAt = null,
                invalidatedAt = null,
                purpose = PhoneOtpPurpose.AUTHENTICATION,
                requestFingerprint = clientFingerprint,
            ),
        )
        delivery.send(phone, code)
        return PhoneOtpRequested(challengeId, expiresAt, now.plus(cooldown))
    }

    @Transactional(noRollbackFor = [PhoneOtpInvalidCodeException::class, PhoneOtpAttemptLimitException::class])
    fun verifyAuthentication(challengeId: UUID, code: String): PhoneAuthVerified {
        val challenge = challenges.findByIdForUpdate(challengeId) ?: throw PhoneOtpNotFoundException()
        if (challenge.purpose != PhoneOtpPurpose.AUTHENTICATION) throw PhoneOtpNotFoundException()
        if (challenge.usedAt != null || challenge.invalidatedAt != null) throw PhoneOtpUsedException()
        val now = clock.instant()
        if (!now.isBefore(challenge.expiresAt)) throw PhoneOtpExpiredException()
        if (challenge.attemptCount >= maxAttempts) throw PhoneOtpAttemptLimitException()
        val supplied = hash(challenge.id, null, challenge.phone, code)
        if (!MessageDigest.isEqual(challenge.otpHash.toByteArray(), supplied.toByteArray())) {
            val attempts = challenge.attemptCount + 1
            challenges.save(challenge.copy(attemptCount = attempts, invalidatedAt = if (attempts >= maxAttempts) now else null))
            if (attempts >= maxAttempts) throw PhoneOtpAttemptLimitException()
            throw PhoneOtpInvalidCodeException()
        }

        val rawToken = "${challenge.id}.${randomSecret()}"
        val exchangeExpiresAt = now.plus(exchangeTtl)
        challenges.save(
            challenge.copy(
                usedAt = now,
                exchangeTokenHash = tokenHash(rawToken),
                exchangeExpiresAt = exchangeExpiresAt,
            ),
        )
        return PhoneAuthVerified(rawToken, exchangeExpiresAt)
    }

    @Transactional
    override fun consumeAuthenticationToken(rawToken: String): String {
        val challengeId = rawToken.substringBefore('.', "").let {
            runCatching { UUID.fromString(it) }.getOrElse { throw PhoneAuthTokenInvalidException() }
        }
        val challenge = challenges.findByIdForUpdate(challengeId) ?: throw PhoneAuthTokenInvalidException()
        if (challenge.purpose != PhoneOtpPurpose.AUTHENTICATION || challenge.usedAt == null ||
            challenge.exchangeTokenHash == null || challenge.exchangeExpiresAt == null
        ) throw PhoneAuthTokenInvalidException()
        if (challenge.consumedAt != null) throw PhoneAuthTokenUsedException()
        val now = clock.instant()
        if (!now.isBefore(challenge.exchangeExpiresAt)) throw PhoneAuthTokenExpiredException()
        if (!MessageDigest.isEqual(
                challenge.exchangeTokenHash.toByteArray(StandardCharsets.US_ASCII),
                tokenHash(rawToken).toByteArray(StandardCharsets.US_ASCII),
            )
        ) throw PhoneAuthTokenInvalidException()
        challenges.save(challenge.copy(consumedAt = now))
        return challenge.phone
    }

    private fun hash(challengeId: UUID, accountId: UUID?, phone: String, code: String): String {
        val mac = Mac.getInstance("HmacSHA256")
        mac.init(secretKey)
        val value = "phone-otp-v1|$challengeId|${accountId ?: "preauth"}|$phone|$code"
        return HexFormat.of().formatHex(mac.doFinal(value.toByteArray(StandardCharsets.UTF_8)))
    }

    private fun fingerprint(value: String): String {
        val mac = Mac.getInstance("HmacSHA256")
        mac.init(secretKey)
        return HexFormat.of().formatHex(mac.doFinal("phone-auth-client-v1|$value".toByteArray(StandardCharsets.UTF_8)))
    }

    private fun tokenHash(token: String): String =
        HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(token.toByteArray(StandardCharsets.UTF_8)))

    private fun randomSecret(): String = ByteArray(32).also(secureRandom::nextBytes).let {
        Base64.getUrlEncoder().withoutPadding().encodeToString(it)
    }
}
