package com.skilledservices.platform.communication.infrastructure.persistence

import org.springframework.beans.factory.annotation.Value
import org.springframework.boot.ApplicationArguments
import org.springframework.boot.ApplicationRunner
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.stereotype.Component
import org.springframework.transaction.PlatformTransactionManager
import org.springframework.transaction.support.TransactionTemplate
import java.nio.ByteBuffer
import java.security.SecureRandom
import java.util.Base64
import java.util.UUID
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

@Component
class MessageEncryption(@Value("\${platform.messaging.encryption-key-base64:}") encodedKey: String) {
    private val key = SecretKeySpec(
        runCatching { Base64.getDecoder().decode(encodedKey) }.getOrNull()?.takeIf { it.size == 32 }
            ?: error("MESSAGE_ENCRYPTION_KEY_BASE64 must contain a base64-encoded 32-byte key"),
        "AES",
    )
    private val random = SecureRandom()

    fun encrypt(id: UUID, conversationId: UUID, body: String): ByteArray {
        val nonce = ByteArray(nonceLength).also(random::nextBytes)
        val cipher = cipher(Cipher.ENCRYPT_MODE, nonce, id, conversationId)
        return byteArrayOf(formatVersion) + nonce + cipher.doFinal(body.encodeToByteArray())
    }

    fun decrypt(id: UUID, conversationId: UUID, encrypted: ByteArray): String {
        check(encrypted.size >= 1 + nonceLength + 16 && encrypted[0] == formatVersion) { "Unsupported message encryption format" }
        val nonce = encrypted.copyOfRange(1, 1 + nonceLength)
        return cipher(Cipher.DECRYPT_MODE, nonce, id, conversationId)
            .doFinal(encrypted, 1 + nonceLength, encrypted.size - 1 - nonceLength).decodeToString()
    }

    private fun cipher(mode: Int, nonce: ByteArray, id: UUID, conversationId: UUID): Cipher =
        Cipher.getInstance("AES/GCM/NoPadding").apply {
            init(mode, key, GCMParameterSpec(128, nonce))
            updateAAD(ByteBuffer.allocate(32).putLong(id.mostSignificantBits).putLong(id.leastSignificantBits)
                .putLong(conversationId.mostSignificantBits).putLong(conversationId.leastSignificantBits).array())
        }

    companion object {
        private const val formatVersion: Byte = 1
        private const val nonceLength = 12
    }
}

@Component
class LegacyMessageEncryption(
    private val jdbc: JdbcTemplate,
    private val encryption: MessageEncryption,
    transactionManager: PlatformTransactionManager,
) : ApplicationRunner {
    private val transaction = TransactionTemplate(transactionManager)

    override fun run(args: ApplicationArguments) = encryptExistingMessages()

    fun encryptExistingMessages() {
        val batchSize = 200
        var after: UUID? = null
        while (true) {
            val rows = transaction.execute {
                val batch = jdbc.query(
                    """select id, conversation_id, body from messages
                       where (cast(? as uuid) is null or id > ?) and body is not null and body <> '[Removed]'
                       order by id limit ? for update""".trimIndent(),
                    { rs, _ -> LegacyMessage(rs.getObject("id", UUID::class.java),
                        rs.getObject("conversation_id", UUID::class.java), rs.getString("body")) },
                    after, after, batchSize,
                )
                jdbc.batchUpdate("update messages set encrypted_body = ?, body = null where id = ?",
                    batch.map { arrayOf<Any>(encryption.encrypt(it.id, it.conversationId, it.body), it.id) })
                batch
            }.orEmpty()
            if (rows.size < batchSize) return
            after = rows.last().id
        }
    }

    private data class LegacyMessage(val id: UUID, val conversationId: UUID, val body: String)
}
