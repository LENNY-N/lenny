package com.skilledservices.platform.requests.application

import com.skilledservices.platform.booking.domain.*
import com.skilledservices.platform.requests.domain.*
import com.skilledservices.platform.shared.events.PlatformNotification
import com.skilledservices.platform.shared.events.PlatformNotificationPort
import com.skilledservices.platform.shared.events.MarketplaceInteractionPolicy
import org.springframework.stereotype.Service
import java.time.Instant
import java.util.UUID

@Service
class RequestsBookingSelectionAdapter(
    private val proposals: ProposalStore,
    private val requests: ServiceRequestStore,
    private val invitations: InvitationStore,
    private val providerEligibility: ProviderRequestEligibility,
    private val activities: MarketplaceActivityStore,
    private val notifications: PlatformNotificationPort,
    private val interactions: MarketplaceInteractionPolicy,
) : BookingSelectionPort {
    override fun lockForAcceptance(customerId: UUID, proposalId: UUID): BookingSelection {
        requests.lockCustomerSelection(customerId)
        val proposal = proposals.findByIdForUpdate(proposalId) ?: throw ProposalNotAcceptableException()
        val request = requests.findByIdForUpdate(proposal.requestId) ?: throw ProposalNotAcceptableException()
        if (request.customerId != customerId) throw BookingNotOwnedException()
        interactions.requireAllowed(customerId, proposal.providerId)
        if (request.status !in setOf(ServiceRequestStatus.OPEN, ServiceRequestStatus.PROVIDER_SELECTED)) throw ProposalNotAcceptableException()
        if (proposal.status !in setOf(ProposalStatus.PENDING, ProposalStatus.ACCEPTED)) throw ProposalNotAcceptableException()
        if (!providerEligibility.isEligibleFor(proposal.providerId, request)) throw ProviderNotEligibleException()
        return BookingSelection(proposal.id, request.id, request.customerId, proposal.providerId,
            proposal.proposedPrice, request.status.name, proposal.status.name, proposal.weeklyOccurrences)
    }

    override fun finalizeSelection(selection: BookingSelection, bookingId: UUID, occurredAt: Instant) {
        val selected = proposals.findByIdForUpdate(selection.proposalId) ?: throw ProposalNotAcceptableException()
        proposals.save(selected.copy(status = ProposalStatus.ACCEPTED, updatedAt = occurredAt))
        rejectPendingProposals(selection.requestId, selection.customerId, occurredAt)
        val request = requests.findByIdForUpdate(selection.requestId) ?: throw ProposalNotAcceptableException()
        requests.save(request.copy(status = ServiceRequestStatus.PROVIDER_SELECTED, providerId = selection.providerId, updatedAt = occurredAt))
        closeCompetingInvitations(request, occurredAt)
        activities.save(MarketplaceActivityEvent(UUID.randomUUID(), "PROPOSAL", selected.id, "PROPOSAL_ACCEPTED", selection.customerId, occurredAt))
        activities.save(MarketplaceActivityEvent(UUID.randomUUID(), "BOOKING", bookingId, "BOOKING_CONFIRMED", selection.customerId, occurredAt))
    }

    private fun closeCompetingInvitations(winner: ServiceRequest, occurredAt: Instant) {
        requests.findOpenInvitationsForUpdate(winner.customerId, winner.categoryId, winner.id)
            .filter(winner::describesSameTask)
            .forEach { request ->
                val invitation = invitations.findByRequestId(request.id) ?: return@forEach
                if (invitation.status !in setOf(InvitationStatus.PENDING, InvitationStatus.ACCEPTED)) return@forEach
                requests.save(request.copy(status = ServiceRequestStatus.CANCELLED, updatedAt = occurredAt, cancelledAt = occurredAt))
                invitations.save(invitation.copy(status = InvitationStatus.UNAVAILABLE, updatedAt = occurredAt))
                rejectPendingProposals(request.id, request.customerId, occurredAt)
                activities.save(MarketplaceActivityEvent(UUID.randomUUID(), "INVITATION", invitation.id,
                    "INVITATION_UNAVAILABLE", request.customerId, occurredAt))
                notifications.publish(PlatformNotification(invitation.providerId, "INVITATION_UNAVAILABLE", "Invitation unavailable",
                    "The customer booked another provider for this task.", "INVITATION", invitation.id))
            }
    }

    private fun rejectPendingProposals(requestId: UUID, customerId: UUID, occurredAt: Instant) {
        proposals.findPendingByRequestIdForUpdate(requestId).forEach { proposal ->
            proposals.save(proposal.copy(status = ProposalStatus.REJECTED, updatedAt = occurredAt, rejectedAt = occurredAt))
            activities.save(MarketplaceActivityEvent(UUID.randomUUID(), "PROPOSAL", proposal.id, "PROPOSAL_REJECTED_BY_SELECTION", customerId, occurredAt))
            notifications.publish(PlatformNotification(proposal.providerId, "PROPOSAL_REJECTED", "Proposal not selected",
                "The customer selected another proposal.", "PROPOSAL", proposal.id))
        }
    }

    override fun requestSnapshot(requestId: UUID): BookingRequestSnapshot {
        val request = requests.findById(requestId) ?: throw BookingNotFoundException()
        return BookingRequestSnapshot(request.id, request.generalArea, request.exactLocation, request.description,
            request.categoryId, request.displayTitle, request.locationUrl)
    }
}
