package com.skilledservices.platform.identity.application

import com.skilledservices.platform.identity.domain.*
import org.springframework.context.ApplicationEventPublisher
import org.springframework.scheduling.annotation.Async
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.security.MessageDigest
import java.security.SecureRandom
import java.time.Clock
import java.time.Duration
import java.util.UUID
import javax.crypto.Mac
import javax.crypto.SecretKey

data class PasswordOtpContact(val channel: PasswordOtpChannel, val address: String)
data class PasswordOtpSession(val accountId: UUID, val credentialVersion: Int)

class PasswordOtpDeliveryRequested(
    val challengeId: UUID, val contact: PasswordOtpContact, val code: String,
)

@Service
class PasswordOtpService(
    private val accounts: AccountStore,
    private val challenges: PasswordOtpStore,
    private val passwords: PasswordHashPort,
    private val events: ApplicationEventPublisher,
    private val secretKey: SecretKey,
    private val clock: Clock,
) {
    private val random = SecureRandom()
    private val ttl = Duration.ofMinutes(5)
    private val cooldown = Duration.ofSeconds(60)
    private val requestWindow = Duration.ofHours(1)

    @Async("passwordOtpExecutor")
    @Transactional
    fun requestReset(contact: PasswordOtpContact) {
        val account = accountFor(contact) ?: return
        issue(account, contact, PasswordOtpPurpose.RESET)
    }

    @Async("passwordOtpExecutor")
    @Transactional
    fun requestChange(session: PasswordOtpSession, channel: PasswordOtpChannel) {
        val account = accountFor(session) ?: return
        val address = account.verifiedAddress(channel) ?: return
        issue(account, PasswordOtpContact(channel, address), PasswordOtpPurpose.CHANGE)
    }

    @Transactional(noRollbackFor = [PasswordOtpInvalidException::class])
    fun reset(contact: PasswordOtpContact, code: String, newPassword: String) {
        PasswordPolicy.validate(newPassword)
        val account = accountFor(contact) ?: throw PasswordOtpInvalidException()
        complete(account, contact, PasswordOtpPurpose.RESET, code, newPassword)
    }

    @Transactional(noRollbackFor = [PasswordOtpInvalidException::class])
    fun change(session: PasswordOtpSession, channel: PasswordOtpChannel, code: String, newPassword: String) {
        PasswordPolicy.validate(newPassword)
        val account = accountFor(session) ?: throw PasswordOtpInvalidException()
        val address = account.verifiedAddress(channel) ?: throw PasswordOtpInvalidException()
        complete(account, PasswordOtpContact(channel, address), PasswordOtpPurpose.CHANGE, code, newPassword)
    }

    private fun accountFor(contact: PasswordOtpContact): Account? {
        val account = when (contact.channel) {
            PasswordOtpChannel.EMAIL -> accounts.findByEmailForUpdate(contact.address)
            PasswordOtpChannel.PHONE -> accounts.findByPhoneForUpdate(contact.address)
        }
        return account?.takeIf { it.canChangePassword() && it.verifiedAddress(contact.channel) == contact.address }
    }

    private fun accountFor(session: PasswordOtpSession): Account? =
        accounts.findByIdForUpdate(session.accountId)?.takeIf {
            it.canChangePassword() && it.credentialVersion == session.credentialVersion
        }

    private fun Account.canChangePassword() = status == AccountStatus.ACTIVE && passwordHash != null

    private fun Account.verifiedAddress(channel: PasswordOtpChannel): String? = when (channel) {
        PasswordOtpChannel.EMAIL -> email.takeIf { emailVerified }
        PasswordOtpChannel.PHONE -> phone.takeIf { phoneVerified }
    }

    private fun issue(account: Account, contact: PasswordOtpContact, purpose: PasswordOtpPurpose) {
        val now = clock.instant()
        val latest = challenges.latest(account.id, purpose)
        if (latest != null && now.isBefore(latest.createdAt.plus(cooldown))) return
        if (challenges.countSince(account.id, purpose, now.minus(requestWindow)) >= 5) return

        val challenge = PasswordOtpChallenge(
            UUID.randomUUID(), account.id, purpose, contact.channel, account.credentialVersion,
            ByteArray(0), now, now.plus(ttl),
        )
        val previousAddress = latest?.let { account.verifiedAddress(it.channel) }
        var code: String
        do {
            code = random.nextInt(1_000_000).toString().padStart(6, '0')
        } while (latest != null && previousAddress != null && MessageDigest.isEqual(latest.codeHash, hash(latest, previousAddress, code)))
        challenges.insert(challenge.copy(codeHash = hash(challenge, contact.address, code)))
        events.publishEvent(PasswordOtpDeliveryRequested(challenge.id, contact, code))
    }

    private fun complete(
        account: Account, contact: PasswordOtpContact, purpose: PasswordOtpPurpose, code: String, newPassword: String,
    ) {
        val challenge = challenges.latest(account.id, purpose) ?: throw PasswordOtpInvalidException()
        val now = clock.instant()
        if (challenge.channel != contact.channel || challenge.credentialVersion != account.credentialVersion ||
            challenge.usedAt != null || !now.isBefore(challenge.expiresAt) || challenge.attempts >= 5
        ) throw PasswordOtpInvalidException()

        if (!MessageDigest.isEqual(challenge.codeHash, hash(challenge, contact.address, code))) {
            challenges.recordAttempt(challenge.id)
            throw PasswordOtpInvalidException()
        }
        challenges.markUsed(challenge.id, now)
        // All access and refresh tokens carry this version and are rejected after it changes.
        accounts.save(account.copy(passwordHash = passwords.hash(newPassword),
            credentialVersion = account.credentialVersion + 1, updatedAt = now))
    }

    private fun hash(challenge: PasswordOtpChallenge, address: String, code: String): ByteArray =
        Mac.getInstance("HmacSHA256").apply { init(secretKey) }.doFinal(
            "lenny-password-otp-v1|${challenge.id}|${challenge.accountId}|${challenge.purpose}|${challenge.channel}|${challenge.credentialVersion}|$address|$code"
                .encodeToByteArray(),
        )
}
