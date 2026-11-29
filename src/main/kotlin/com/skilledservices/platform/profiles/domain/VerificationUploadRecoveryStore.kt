package com.skilledservices.platform.profiles.domain

import java.time.Instant
import java.util.UUID

data class VerificationUploadObject(val objectId: UUID, val verificationId: UUID) {
    val storageKey: String get() = "verification/$verificationId/$objectId"
}

interface VerificationUploadRecoveryStore {
    fun add(objects: List<VerificationUploadObject>, retryAt: Instant)
    fun lockByIds(ids: List<UUID>): List<VerificationUploadObject>
    fun lockDue(now: Instant): List<VerificationUploadObject>
    fun remove(ids: List<UUID>)
    fun defer(id: UUID, retryAt: Instant)
}
