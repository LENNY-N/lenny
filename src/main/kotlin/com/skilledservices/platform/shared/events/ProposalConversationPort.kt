package com.skilledservices.platform.shared.events

import java.util.UUID

fun interface ProposalConversationPort {
    fun openForProposal(requestId: UUID, customerId: UUID, providerId: UUID)
}
