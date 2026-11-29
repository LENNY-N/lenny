package com.skilledservices.platform.profiles.domain

import java.time.Instant
import java.util.UUID

enum class VerificationUploadState { RESERVED, SETTLED, UNCERTAIN }

data class VerificationUploadObject(
    val objectId: UUID,
    val verificationId: UUID,
    val state: VerificationUploadState = VerificationUploadState.RESERVED,
) {
    val storageKey: String get() = "verification/$verificationId/$objectId"
}

interface VerificationUploadRecoveryStore {
    fun add(objects: List<VerificationUploadObject>, retryAt: Instant)
    fun lockByIds(ids: List<UUID>): List<VerificationUploadObject>
    fun lockDue(now: Instant): List<VerificationUploadObject>
    fun remove(ids: List<UUID>)
    fun defer(id: UUID, retryAt: Instant, state: VerificationUploadState)
}
