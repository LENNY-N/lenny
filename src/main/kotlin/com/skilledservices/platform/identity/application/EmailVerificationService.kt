package com.skilledservices.platform.identity.application

import com.skilledservices.platform.identity.domain.Account
import com.skilledservices.platform.identity.domain.AccountNotFoundException
import com.skilledservices.platform.identity.domain.AccountStore
import com.skilledservices.platform.identity.domain.EmailVerificationChallenge
import com.skilledservices.platform.identity.domain.EmailVerificationChallengeStore
import com.skilledservices.platform.identity.domain.EmailVerificationExpiredException
import com.skilledservices.platform.identity.domain.EmailVerificationInvalidException
import com.skilledservices.platform.identity.domain.EmailVerificationUsedException
import org.springframework.context.ApplicationEventPublisher
import org.springframework.scheduling.annotation.Async
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.nio.charset.StandardCharsets.US_ASCII
import java.nio.charset.StandardCharsets.UTF_8
import java.security.MessageDigest
import java.security.SecureRandom
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.util.HexFormat
import java.util.UUID
import javax.crypto.Mac
import javax.crypto.SecretKey

class EmailVerificationDeliveryRequested(
    val challengeId: UUID,
    val email: String,
    val code: String,
)

@Service
class EmailVerificationService(
    private val accounts: AccountStore,
    private val challenges: EmailVerificationChallengeStore,
    private val events: ApplicationEventPublisher,
    private val secretKey: SecretKey,
    private val clock: Clock,
) : EmailVerificationIssuancePort {
    private val secureRandom = SecureRandom()
    private val ttl = Duration.ofMinutes(5)
    private val cooldown = Duration.ofSeconds(60)
    private val rateWindow = Duration.ofHours(1)
    private val requestLimit = 5L
    private val attemptLimit = 5

    @Transactional
    override fun issueForRegistration(account: Account) {
        issue(account)
    }

    @Async("emailVerificationResendExecutor")
    @Transactional
    fun resend(emailValue: String) {
        val account = accounts.findByEmailForUpdate(emailValue.trim().lowercase()) ?: return
        if (!account.emailVerified) issue(account)
    }

    @Transactional
    override fun issueForChangedEmail(accountId: UUID) {
        val account = accounts.findByIdForUpdate(accountId) ?: throw AccountNotFoundException()
        issue(account)
    }

    @Transactional(noRollbackFor = [EmailVerificationInvalidException::class])
    fun verifyCode(emailValue: String, code: String): AccountContactSnapshot {
        val email = emailValue.trim().lowercase()
        val account = accounts.findByEmailForUpdate(email) ?: throw EmailVerificationInvalidException()
        val challenge = challenges.findLatest(account.id, email) ?: throw EmailVerificationInvalidException()
        val attempts = challenge.otpAttemptCount ?: throw EmailVerificationInvalidException()
        val now = clock.instant()
        if (account.emailVerified || challenge.usedAt != null || challenge.invalidatedAt != null ||
            !now.isBefore(challenge.expiresAt) || attempts >= attemptLimit
        ) throw EmailVerificationInvalidException()

        if (!matches(challenge, code, "email-otp-v1")) {
            val attemptCount = attempts + 1
            challenges.save(
                challenge.copy(
                    otpAttemptCount = attemptCount,
                    invalidatedAt = now.takeIf { attemptCount == attemptLimit },
                ),
            )
            throw EmailVerificationInvalidException()
        }
        return consume(challenge, account, now)
    }

    // Existing verification links remain valid through their original expiry.
    @Transactional
    fun verifyLegacyToken(rawToken: String): AccountContactSnapshot {
        val challengeId = runCatching { UUID.fromString(rawToken.substringBefore('.', "")) }
            .getOrElse { throw EmailVerificationInvalidException() }
        val accountId = challenges.findAccountId(challengeId) ?: throw EmailVerificationInvalidException()
        val account = accounts.findByIdForUpdate(accountId) ?: throw EmailVerificationInvalidException()
        val challenge = challenges.findByIdForUpdate(challengeId) ?: throw EmailVerificationInvalidException()
        if (challenge.otpAttemptCount != null || account.email != challenge.email ||
            !matches(challenge, rawToken, "email-verification-v1")
        ) throw EmailVerificationInvalidException()
        if (challenge.usedAt != null) throw EmailVerificationUsedException()
        if (challenge.invalidatedAt != null || account.emailVerified) throw EmailVerificationInvalidException()
        val now = clock.instant()
        if (!now.isBefore(challenge.expiresAt)) throw EmailVerificationExpiredException()
        return consume(challenge, account, now)
    }

    private fun consume(challenge: EmailVerificationChallenge, account: Account, now: Instant): AccountContactSnapshot {
        challenges.save(challenge.copy(usedAt = now))
        challenges.invalidateOpen(account.id, now)
        return accounts.save(account.copy(emailVerified = true, updatedAt = now)).toContactSnapshot()
    }

    private fun issue(account: Account) {
        val email = account.email ?: return
        val now = clock.instant()
        val latest = challenges.findLatest(account.id, email)
        if (latest != null && now.isBefore(latest.createdAt.plus(cooldown))) return
        val since = now.minus(rateWindow)
        if (challenges.countCreatedForAccountSince(account.id, since) >= requestLimit ||
            challenges.countCreatedForEmailSince(email, since) >= requestLimit
        ) return

        challenges.invalidateOpen(account.id, now)
        val id = UUID.randomUUID()
        var code: String
        do {
            code = secureRandom.nextInt(1_000_000).toString().padStart(6, '0')
        } while (latest?.otpAttemptCount != null && matches(latest, code, "email-otp-v1"))

        challenges.save(
            EmailVerificationChallenge(
                id = id,
                accountId = account.id,
                email = email,
                tokenHash = hash(id, account.id, email, code, "email-otp-v1"),
                createdAt = now,
                expiresAt = now.plus(ttl),
                usedAt = null,
                invalidatedAt = null,
                otpAttemptCount = 0,
            ),
        )
        events.publishEvent(EmailVerificationDeliveryRequested(id, email, code))
    }

    private fun matches(challenge: EmailVerificationChallenge, value: String, purpose: String): Boolean =
        MessageDigest.isEqual(
            challenge.tokenHash.toByteArray(US_ASCII),
            hash(challenge.id, challenge.accountId, challenge.email, value, purpose).toByteArray(US_ASCII),
        )

    private fun hash(id: UUID, accountId: UUID, email: String, value: String, purpose: String): String {
        val mac = Mac.getInstance("HmacSHA256")
        mac.init(secretKey)
        return HexFormat.of().formatHex(mac.doFinal("$purpose|$id|$accountId|$email|$value".toByteArray(UTF_8)))
    }
}
