package com.skilledservices.platform.identity.infrastructure.persistence

import com.skilledservices.platform.identity.domain.PasswordOtpChallenge
import com.skilledservices.platform.identity.domain.PasswordOtpChannel
import com.skilledservices.platform.identity.domain.PasswordOtpPurpose
import com.skilledservices.platform.identity.domain.PasswordOtpStore
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.stereotype.Repository
import java.time.Instant
import java.time.ZoneOffset
import java.util.UUID

@Repository
class JdbcPasswordOtpStore(private val jdbc: JdbcTemplate) : PasswordOtpStore {
    override fun latest(accountId: UUID, purpose: PasswordOtpPurpose): PasswordOtpChallenge? = jdbc.query(
        """
        select id, channel, credential_version, code_hash, created_at, expires_at, attempts, used_at
        from password_otp_challenges where account_id = ? and purpose = ?
        order by created_at desc, id desc limit 1
        """.trimIndent(),
        { row, _ ->
            PasswordOtpChallenge(row.getObject("id", UUID::class.java), accountId, purpose,
                PasswordOtpChannel.valueOf(row.getString("channel")), row.getInt("credential_version"),
                row.getBytes("code_hash"), row.getTimestamp("created_at").toInstant(),
                row.getTimestamp("expires_at").toInstant(), row.getInt("attempts"), row.getTimestamp("used_at")?.toInstant())
        }, accountId, purpose.name,
    ).firstOrNull()

    override fun countSince(accountId: UUID, purpose: PasswordOtpPurpose, since: Instant): Long = jdbc.queryForObject(
        "select count(*) from password_otp_challenges where account_id = ? and purpose = ? and created_at > ?",
        Long::class.java, accountId, purpose.name, since.atOffset(ZoneOffset.UTC),
    ) ?: 0

    override fun insert(challenge: PasswordOtpChallenge) {
        jdbc.update(
            """
            insert into password_otp_challenges(id, account_id, purpose, channel, credential_version, code_hash, created_at, expires_at)
            values (?, ?, ?, ?, ?, ?, ?, ?)
            """.trimIndent(),
            challenge.id, challenge.accountId, challenge.purpose.name, challenge.channel.name,
            challenge.credentialVersion, challenge.codeHash, challenge.createdAt.atOffset(ZoneOffset.UTC),
            challenge.expiresAt.atOffset(ZoneOffset.UTC),
        )
    }

    override fun recordAttempt(id: UUID) {
        jdbc.update("update password_otp_challenges set attempts = attempts + 1 where id = ?", id)
    }

    override fun markUsed(id: UUID, now: Instant) {
        jdbc.update("update password_otp_challenges set used_at = ? where id = ?", now.atOffset(ZoneOffset.UTC), id)
    }
}
