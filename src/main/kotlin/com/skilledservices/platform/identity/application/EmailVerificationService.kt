package com.skilledservices.platform.identity.application

import com.skilledservices.platform.identity.domain.Account
import com.skilledservices.platform.identity.domain.AccountNotFoundException
import com.skilledservices.platform.identity.domain.AccountStore
import com.skilledservices.platform.identity.domain.EmailVerificationChallenge
import com.skilledservices.platform.identity.domain.EmailVerificationChallengeStore
import com.skilledservices.platform.identity.domain.EmailVerificationCooldownException
import com.skilledservices.platform.identity.domain.EmailVerificationExpiredException
import com.skilledservices.platform.identity.domain.EmailVerificationInvalidException
import com.skilledservices.platform.identity.domain.EmailVerificationRateLimitException
import com.skilledservices.platform.identity.domain.EmailVerificationUsedException
import org.springframework.context.ApplicationEventPublisher
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.security.SecureRandom
import java.time.Clock
import java.time.Duration
import java.util.Base64
import java.util.HexFormat
import java.util.UUID
import javax.crypto.Mac
import javax.crypto.SecretKey

data class EmailVerificationDeliveryRequested(
    val challengeId: UUID,
    val email: String,
    val rawToken: String,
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
    private val ttl = Duration.ofHours(24)
    private val cooldown = Duration.ofSeconds(60)
    private val rateWindow = Duration.ofHours(1)
    private val requestLimit = 5L

    @Transactional
    override fun issueForRegistration(account: Account) {
        val email = account.email ?: return
        issue(account, email, enforceLimits = false)
    }

    @Transactional
    fun resend(emailValue: String) {
        val email = emailValue.trim().lowercase()
        val account = accounts.findByEmail(email) ?: return
        if (account.emailVerified) return
        issue(account, email, enforceLimits = true)
    }

    @Transactional
    override fun issueForChangedEmail(accountId: UUID) {
        val account = accounts.findByIdForUpdate(accountId) ?: throw AccountNotFoundException()
        val email = account.email ?: return
        issue(account, email, enforceLimits = false)
    }

    @Transactional
    fun verify(rawToken: String): AccountContactSnapshot {
        val challengeId = rawToken.substringBefore('.', "").let {
            runCatching { UUID.fromString(it) }.getOrElse { throw EmailVerificationInvalidException() }
        }
        val challenge = challenges.findByIdForUpdate(challengeId) ?: throw EmailVerificationInvalidException()
        if (challenge.usedAt != null) throw EmailVerificationUsedException()
        if (challenge.invalidatedAt != null) throw EmailVerificationInvalidException()
        val now = clock.instant()
        if (!now.isBefore(challenge.expiresAt)) throw EmailVerificationExpiredException()
        if (!constantTimeEquals(challenge.tokenHash, hash(challenge.id, challenge.accountId, challenge.email, rawToken))) {
            throw EmailVerificationInvalidException()
        }
        val account = accounts.findByIdForUpdate(challenge.accountId) ?: throw EmailVerificationInvalidException()
        if (account.email != challenge.email) throw EmailVerificationInvalidException()
        challenges.save(challenge.copy(usedAt = now))
        challenges.invalidateOpen(account.id, now)
        return accounts.save(account.copy(emailVerified = true, updatedAt = now)).toContactSnapshot()
    }

    private fun issue(account: Account, email: String, enforceLimits: Boolean) {
        val now = clock.instant()
        if (enforceLimits) {
            val latest = challenges.findLatest(account.id, email)
            if (latest != null && now.isBefore(latest.createdAt.plus(cooldown))) {
                throw EmailVerificationCooldownException()
            }
            val since = now.minus(rateWindow)
            if (challenges.countCreatedForAccountSince(account.id, since) >= requestLimit ||
                challenges.countCreatedForEmailSince(email, since) >= requestLimit
            ) throw EmailVerificationRateLimitException()
        }
        challenges.invalidateOpen(account.id, now)
        val id = UUID.randomUUID()
        val rawToken = "$id.${randomSecret()}"
        challenges.save(
            EmailVerificationChallenge(
                id = id,
                accountId = account.id,
                email = email,
                tokenHash = hash(id, account.id, email, rawToken),
                createdAt = now,
                expiresAt = now.plus(ttl),
                usedAt = null,
                invalidatedAt = null,
            ),
        )
        events.publishEvent(EmailVerificationDeliveryRequested(id, email, rawToken))
    }

    private fun hash(challengeId: UUID, accountId: UUID, email: String, rawToken: String): String {
        val mac = Mac.getInstance("HmacSHA256")
        mac.init(secretKey)
        val value = "email-verification-v1|$challengeId|$accountId|$email|$rawToken"
        return HexFormat.of().formatHex(mac.doFinal(value.toByteArray(StandardCharsets.UTF_8)))
    }

    private fun randomSecret(): String = ByteArray(32).also(secureRandom::nextBytes).let {
        Base64.getUrlEncoder().withoutPadding().encodeToString(it)
    }

    private fun constantTimeEquals(expected: String, actual: String): Boolean = MessageDigest.isEqual(
        expected.toByteArray(StandardCharsets.US_ASCII),
        actual.toByteArray(StandardCharsets.US_ASCII),
    )
}
