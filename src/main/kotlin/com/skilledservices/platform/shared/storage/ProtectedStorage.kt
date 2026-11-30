package com.skilledservices.platform.shared.storage

import java.time.Instant
import java.util.UUID

data class ProtectedObject(
    val id: UUID,
    val storageKey: String,
    val createdBy: UUID,
    val createdAt: Instant,
)

interface ProtectedObjectStore {
    fun save(protectedObject: ProtectedObject): ProtectedObject
    fun findById(id: UUID): ProtectedObject?
    fun deleteById(id: UUID)
}

interface ProtectedObjectStorage {
    fun put(storageKey: String, content: ByteArray, contentType: String)
    fun get(storageKey: String): ByteArray
    fun delete(storageKey: String)
}

interface ProtectedUploadPolicy {
    val maxFileSizeBytes: Long
    val allowedContentTypes: Set<String>
}

open class ProtectedStorageUnavailableException : RuntimeException("Protected file storage is temporarily unavailable")

// The remote writer may still complete after the caller receives this failure.
class ProtectedObjectWriteOutcomeUnknownException : ProtectedStorageUnavailableException()

private val PROTECTED_STORAGE_KEY_PATTERN = Regex("[a-zA-Z0-9/_-]{1,512}")

internal fun validatedProtectedStorageKey(storageKey: String): String {
    require(PROTECTED_STORAGE_KEY_PATTERN.matches(storageKey)) { "Invalid protected storage key" }
    require(storageKey.split('/').none { it.isBlank() || it == "." || it == ".." }) {
        "Invalid protected storage key path"
    }
    return storageKey
}
