package com.skilledservices.platform.shared.events

import java.util.UUID

fun interface MarketplaceInteractionPolicy {
    fun requireAllowed(firstAccountId: UUID, secondAccountId: UUID)
}

interface MarketplaceInteractionQuery {
    fun isBlocked(firstAccountId: UUID, secondAccountId: UUID): Boolean
    fun blockedCounterparts(accountId: UUID, counterpartIds: Set<UUID>): Set<UUID>
}
