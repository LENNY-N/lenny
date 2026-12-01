package com.skilledservices.platform.marketplace.application

import java.time.Instant
import java.util.UUID

internal const val MIN_COMPLETION_SAMPLE = 5L
internal const val MIN_INVITATION_RESPONSE_SAMPLE = 3L
internal const val INVITATION_RESPONSE_WINDOW_DAYS = 90

data class ProviderReliabilitySignals(
    val completedBookings: Long = 0,
    val eligibleConcludedBookings: Long = 0,
    val completionRate: Double? = null,
    val invitationResponseSampleSize: Long = 0,
    val typicalInvitationResponseSeconds: Long? = null,
    val invitationResponseWindowDays: Int = INVITATION_RESPONSE_WINDOW_DAYS,
)

data class ProviderInvitationResponseSummary(val count: Long, val medianSeconds: Long)

interface ProviderInvitationResponseQuery {
    fun summaries(providerIds: Set<UUID>, since: Instant): Map<UUID, ProviderInvitationResponseSummary>
}
