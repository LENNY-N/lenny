package com.skilledservices.platform.booking.application

import java.util.UUID

data class ProviderBookingReliability(val completed: Long, val concluded: Long)

interface ProviderBookingReliabilityQuery {
    fun summaries(providerIds: Set<UUID>): Map<UUID, ProviderBookingReliability>
}
