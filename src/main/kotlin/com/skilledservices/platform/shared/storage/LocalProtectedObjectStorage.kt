package com.skilledservices.platform.shared.storage

import org.springframework.boot.context.properties.ConfigurationProperties
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty
import org.springframework.stereotype.Component
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardOpenOption

@ConfigurationProperties("platform.protected-storage")
data class ProtectedStorageProperties(
    val backend: String = "local",
    val localRoot: String = "./data/protected",
    override val maxFileSizeBytes: Long = 10_485_760,
    override val allowedContentTypes: Set<String> = setOf("application/pdf", "image/jpeg", "image/png"),
) : ProtectedUploadPolicy {
    init {
        require(backend in setOf("local", "supabase-s3")) {
            "platform.protected-storage.backend must be local or supabase-s3"
        }
    }
}

@Component
@ConditionalOnProperty(
    prefix = "platform.protected-storage",
    name = ["backend"],
    havingValue = "local",
    matchIfMissing = true,
)
class LocalProtectedObjectStorage(properties: ProtectedStorageProperties) : ProtectedObjectStorage {
    private val root: Path = Path.of(properties.localRoot).toAbsolutePath().normalize()

    override fun put(storageKey: String, content: ByteArray, contentType: String) {
        val target = resolveSafely(storageKey)
        Files.createDirectories(target.parent)
        Files.write(target, content, StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE)
    }

    override fun get(storageKey: String): ByteArray = Files.readAllBytes(resolveSafely(storageKey))
    override fun delete(storageKey: String) { Files.deleteIfExists(resolveSafely(storageKey)) }

    private fun resolveSafely(storageKey: String): Path {
        val resolved = root.resolve(validatedProtectedStorageKey(storageKey)).normalize()
        require(resolved.startsWith(root)) { "Protected storage key escapes configured root" }
        return resolved
    }
}
