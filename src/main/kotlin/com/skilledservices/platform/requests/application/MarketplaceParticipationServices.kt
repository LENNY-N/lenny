package com.skilledservices.platform.requests.application

import com.skilledservices.platform.shared.events.MarketplaceInteractionQuery

import com.skilledservices.platform.identity.application.IdentityAccountQuery
import com.skilledservices.platform.identity.domain.AccountStatus
import com.skilledservices.platform.marketplace.domain.ProviderCategoryStore
import com.skilledservices.platform.marketplace.domain.ServiceCategory
import com.skilledservices.platform.marketplace.domain.ServiceCategoryStore
import com.skilledservices.platform.marketplace.domain.supportsWeeklySessions
import com.skilledservices.platform.shared.text.TextSearch
import com.skilledservices.platform.profiles.application.DiscoverableProviderProfile
import com.skilledservices.platform.profiles.application.ProviderDiscoveryProfileQuery
import com.skilledservices.platform.profiles.application.ProviderEligibilityService
import com.skilledservices.platform.profiles.application.ProviderServiceAreaMatcher
import com.skilledservices.platform.profiles.domain.CustomerProfileStore
import com.skilledservices.platform.requests.domain.*
import com.skilledservices.platform.shared.api.PageResponse
import com.skilledservices.platform.shared.events.PlatformNotification
import com.skilledservices.platform.shared.events.PlatformNotificationPort
import com.skilledservices.platform.shared.events.MarketplaceInteractionPolicy
import com.skilledservices.platform.shared.events.ProposalConversationPort
import org.springframework.dao.DataIntegrityViolationException
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.math.BigDecimal
import java.math.RoundingMode
import java.time.Clock
import java.util.UUID

@Service
class ProviderRequestEligibility(
    private val eligibility: ProviderEligibilityService,
    private val identity: IdentityAccountQuery,
    private val assignments: ProviderCategoryStore,
    private val categories: ServiceCategoryStore,
    private val profiles: ProviderDiscoveryProfileQuery,
    private val serviceAreas: ProviderServiceAreaMatcher,
    private val blocks: MarketplaceInteractionQuery,
) {
    fun requireMarketplace(providerId: UUID) {
        if (!isMarketplaceEligible(providerId)) throw ProviderNotEligibleException()
    }

    fun isEligibleFor(providerId: UUID, request: ServiceRequest): Boolean {
        if (providerId == request.customerId || blocks.isBlocked(providerId, request.customerId) ||
            !isMarketplaceEligible(providerId)) return false
        val providerArea = profiles.findByProviderId(providerId)?.serviceArea ?: return false
        if (!serviceAreas.covers(providerArea, request.generalArea)) return false
        val requested = categories.findById(request.categoryId)?.takeIf { it.active } ?: return false
        return offersActiveCategory(providerId, requested)
    }

    fun offersActiveCategory(providerId: UUID, requested: ServiceCategory): Boolean =
        requested.active && assignments.findByProviderId(providerId)
            .mapNotNull { categories.findById(it.categoryId) }
            .any { offersCategory(it, requested) }

    fun eligibleJobs(providerId: UUID, requests: List<ServiceRequest>, query: String? = null): List<ServiceRequest> {
        requireMarketplace(providerId)
        val search = TextSearch(query)
        val providerArea = profiles.findByProviderId(providerId)?.serviceArea ?: return emptyList()
        val categoryMap = categories.findAll().filter { it.active }.associateBy { it.id }
        val offered = assignments.findByProviderId(providerId).mapNotNull { categoryMap[it.categoryId] }
        val blocked = blocks.blockedCounterparts(providerId, requests.map { it.customerId }.toSet())
        return requests.filter { request ->
            if (request.customerId == providerId || request.customerId in blocked) return@filter false
            val requested = categoryMap[request.categoryId] ?: return@filter false
            offered.any { offersCategory(it, requested) } && serviceAreas.covers(providerArea, request.generalArea) &&
                request.matchesSearch(search, serviceAreas, categoryMap)
        }
    }

    private fun isMarketplaceEligible(providerId: UUID): Boolean =
        identity.accountStatus(providerId) == AccountStatus.ACTIVE && eligibility.isMarketplaceEligible(providerId)

    private fun offersCategory(offered: ServiceCategory, requested: ServiceCategory): Boolean =
        offered.active && (offered.id == requested.id || (requested.parentId == null && offered.parentId == requested.id))

    fun profile(providerId: UUID): DiscoverableProviderProfile? = profiles.findByProviderId(providerId)
}

data class ProviderJobDetails(val request: ServiceRequest, val attachments: List<RequestAttachment>, val customerName: String?, val myProposal: Proposal?)

@Service
class ProviderJobService(
    private val requests: ServiceRequestStore,
    private val attachments: RequestAttachmentStore,
    private val providerEligibility: ProviderRequestEligibility,
    private val customerProfiles: CustomerProfileStore,
    private val proposals: ProposalStore,
) {
    @Transactional(readOnly = true)
    fun list(providerId: UUID, page: Int, size: Int, query: String? = null): PageResponse<ProviderJobDetails> {
        requirePage(page, size)
        val eligible = providerEligibility.eligibleJobs(providerId, requests.findOpenJobPostings(), query)
        val from = (page.toLong() * size).coerceAtMost(eligible.size.toLong()).toInt()
        val to = (from + size).coerceAtMost(eligible.size)
        val pageRequests = eligible.subList(from, to)
        val requestIds = pageRequests.map { it.id }.toSet()
        val attachmentMap = attachments.findByRequestIds(requestIds)
        val providerProposals = proposals.findByProviderAndRequests(providerId, requestIds)
        val names = pageRequests.map { it.customerId }.distinct().associateWith { customerProfiles.findByAccountId(it)?.fullName }
        val items = pageRequests.map {
            ProviderJobDetails(it, attachmentMap[it.id].orEmpty(), names[it.customerId]?.takeIf(String::isNotBlank), providerProposals[it.id])
        }
        val pages = if (eligible.isEmpty()) 0 else (eligible.size + size - 1) / size
        return PageResponse(items, page, size, eligible.size.toLong(), pages, to < eligible.size)
    }

    @Transactional(readOnly = true)
    fun get(providerId: UUID, requestId: UUID): ProviderJobDetails {
        val request = jobRequest(providerId, requestId, includeSelected = false)
        return ProviderJobDetails(request, attachments.findByRequestId(request.id),
            customerProfiles.findByAccountId(request.customerId)?.fullName?.takeIf(String::isNotBlank),
            proposals.findByRequestAndProvider(request.id, providerId))
    }

    @Transactional(readOnly = true)
    fun customerRequest(providerId: UUID, requestId: UUID): ServiceRequest =
        jobRequest(providerId, requestId, includeSelected = true)

    private fun jobRequest(providerId: UUID, requestId: UUID, includeSelected: Boolean): ServiceRequest {
        providerEligibility.requireMarketplace(providerId)
        val request = requests.findById(requestId) ?: throw JobNotOpenException()
        if (request.type != ServiceRequestType.JOB_POSTING) throw JobNotOpenException()
        if (request.customerId == providerId) throw JobNotEligibleException()
        if (includeSelected && request.status == ServiceRequestStatus.PROVIDER_SELECTED && request.providerId == providerId) return request
        if (request.status != ServiceRequestStatus.OPEN) throw JobNotOpenException()
        if (!providerEligibility.isEligibleFor(providerId, request)) throw JobNotEligibleException()
        return request
    }

    private fun requirePage(page: Int, size: Int) { if (page < 0 || size !in 1..100) throw InvalidRequestException("page must be non-negative and size must be between 1 and 100") }
}

@Service
class InvitationResponseService(
    private val invitations: InvitationStore,
    private val requests: ServiceRequestStore,
    private val providerEligibility: ProviderRequestEligibility,
    private val activities: MarketplaceActivityStore,
    private val notifications: PlatformNotificationPort,
    private val clock: Clock,
    private val interactions: MarketplaceInteractionPolicy,
) {
    @Transactional
    fun accept(providerId: UUID, invitationId: UUID) = respond(providerId, invitationId, InvitationStatus.ACCEPTED)

    @Transactional
    fun decline(providerId: UUID, invitationId: UUID) = respond(providerId, invitationId, InvitationStatus.DECLINED)

    private fun respond(providerId: UUID, invitationId: UUID, target: InvitationStatus): DirectInvitation {
        providerEligibility.requireMarketplace(providerId)
        // The customer withdrawal flow locks the request first. Use the same order here.
        val requestId = invitations.findRequestId(invitationId, providerId) ?: run {
            if (invitations.findById(invitationId) == null) throw InvitationNotFoundException()
            throw InvitationNotOwnedException()
        }
        val request = requests.findByIdForUpdate(requestId) ?: throw RequestNotFoundException()
        val invitation = invitations.findByIdForUpdate(invitationId) ?: throw InvitationNotFoundException()
        if (invitation.providerId != providerId) throw InvitationNotOwnedException()
        interactions.requireAllowed(providerId, request.customerId)
        if (invitation.status == target) return invitation
        if (invitation.status != InvitationStatus.PENDING) throw InvitationNotPendingException()
        if (request.status != ServiceRequestStatus.OPEN) throw InvitationNotPendingException()
        val now = clock.instant()
        val saved = invitations.save(invitation.copy(status = target, updatedAt = now))
        activities.save(MarketplaceActivityEvent(UUID.randomUUID(), "INVITATION", saved.id,
            if (target == InvitationStatus.ACCEPTED) "INVITATION_ACCEPTED" else "INVITATION_DECLINED", providerId, now))
        notifications.publish(PlatformNotification(request.customerId,
            if (target == InvitationStatus.ACCEPTED) "INVITATION_ACCEPTED" else "INVITATION_DECLINED",
            if (target == InvitationStatus.ACCEPTED) "Invitation accepted" else "Invitation declined",
            "A provider responded to your service invitation.", "INVITATION", saved.id))
        return saved
    }
}

data class SubmitProposalCommand(
    val proposedPrice: BigDecimal,
    val expectedTimeline: String,
    val providerMessage: String,
    val conditions: String?,
    val weeklyOccurrences: Int = 1,
)

data class CustomerProposalDetails(val proposal: Proposal, val provider: DiscoverableProviderProfile?, val isBlocked: Boolean = false)

@Service
class ProposalService(
    private val proposals: ProposalStore,
    private val requests: ServiceRequestStore,
    private val invitations: InvitationStore,
    private val providerEligibility: ProviderRequestEligibility,
    private val categories: ServiceCategoryStore,
    private val identity: IdentityAccountQuery,
    private val activities: MarketplaceActivityStore,
    private val notifications: PlatformNotificationPort,
    private val interactionPolicy: MarketplaceInteractionPolicy,
    private val conversations: ProposalConversationPort,
    private val clock: Clock,
    private val blocks: MarketplaceInteractionQuery,
) {
    @Transactional(readOnly = true)
    fun listForProvider(providerId: UUID, page: Int, size: Int): PageResponse<Proposal> {
        if (page < 0 || size !in 1..100) throw InvalidRequestException("page must be non-negative and size must be between 1 and 100")
        val result = proposals.findByProvider(providerId, page, size)
        val pages = ((result.totalItems + size - 1) / size).toInt()
        return PageResponse(result.items, page, size, result.totalItems, pages, page.toLong() + 1 < pages)
    }

    @Transactional
    fun submit(providerId: UUID, requestId: UUID, command: SubmitProposalCommand): Proposal {
        providerEligibility.requireMarketplace(providerId)
        val request = requests.findByIdForUpdate(requestId) ?: throw RequestNotFoundException()
        interactionPolicy.requireAllowed(providerId, request.customerId)
        if (request.status != ServiceRequestStatus.OPEN) throw JobNotOpenException()
        when (request.type) {
            ServiceRequestType.DIRECT_INVITATION -> {
                val invitation = invitations.findByRequestId(request.id) ?: throw InvitationNotFoundException()
                if (invitation.providerId != providerId) throw InvitationNotOwnedException()
                if (invitation.status != InvitationStatus.ACCEPTED) throw InvitationNotPendingException()
            }
            ServiceRequestType.JOB_POSTING -> if (!providerEligibility.isEligibleFor(providerId, request)) throw JobNotEligibleException()
        }
        if (proposals.findByRequestAndProvider(requestId, providerId) != null) throw ProposalAlreadyExistsException()
        if (command.weeklyOccurrences !in 1..12) throw InvalidRequestException("weeklyOccurrences must be between 1 and 12")
        if (command.weeklyOccurrences > 1 && !categories.supportsWeeklySessions(request.categoryId)) {
            throw InvalidRequestException("Weekly scheduling is available for tutoring and house cleaning")
        }
        val price = runCatching { command.proposedPrice.setScale(2, RoundingMode.UNNECESSARY) }.getOrElse { throw InvalidBudgetRangeException() }
        if (price.signum() <= 0) throw InvalidBudgetRangeException()
        val timeline = clean(command.expectedTimeline, "expectedTimeline", 2, 500)
        val message = clean(command.providerMessage, "providerMessage", 10, 4000)
        val conditions = command.conditions?.trim()?.takeIf { it.isNotEmpty() }?.also { if (it.length > 2000) throw InvalidRequestException("conditions must not exceed 2000 characters") }
        val now = clock.instant()
        val proposal = try {
            proposals.save(Proposal(UUID.randomUUID(), requestId, providerId, price, timeline, message, conditions,
                ProposalStatus.PENDING, now, now, null, null, command.weeklyOccurrences))
        } catch (_: DataIntegrityViolationException) { throw ProposalAlreadyExistsException() }
        conversations.openForProposal(request.id, request.customerId, providerId)
        activities.save(MarketplaceActivityEvent(UUID.randomUUID(), "PROPOSAL", proposal.id, "PROPOSAL_SUBMITTED", providerId, now))
        notifications.publish(PlatformNotification(request.customerId, "PROPOSAL_RECEIVED", "Proposal received",
            "A provider submitted a proposal for your service request.", "PROPOSAL", proposal.id))
        return proposal
    }

    @Transactional
    fun withdraw(providerId: UUID, proposalId: UUID): Proposal {
        val proposal = proposals.findByIdForUpdate(proposalId) ?: throw ProposalNotFoundException()
        if (proposal.providerId != providerId) throw ProposalNotOwnedException()
        if (proposal.status != ProposalStatus.PENDING) throw ProposalNotPendingException()
        val now = clock.instant()
        val saved = proposals.save(proposal.copy(status = ProposalStatus.WITHDRAWN, updatedAt = now, withdrawnAt = now))
        activities.save(MarketplaceActivityEvent(UUID.randomUUID(), "PROPOSAL", saved.id, "PROPOSAL_WITHDRAWN", providerId, now))
        val request = requests.findById(saved.requestId) ?: throw RequestNotFoundException()
        notifications.publish(PlatformNotification(request.customerId, "PROPOSAL_WITHDRAWN", "Proposal withdrawn",
            "A provider withdrew their proposal.", "PROPOSAL", saved.id))
        return saved
    }

    @Transactional(readOnly = true)
    fun listForCustomer(customerId: UUID, requestId: UUID): List<CustomerProposalDetails> {
        requireCustomer(customerId)
        val request = requests.findById(requestId) ?: throw RequestNotFoundException()
        if (request.customerId != customerId) throw RequestNotOwnedException()
        return proposals.findByRequestId(requestId).map { customerDetails(it) }
    }

    @Transactional(readOnly = true)
    fun getForCustomer(customerId: UUID, proposalId: UUID): CustomerProposalDetails {
        requireCustomer(customerId)
        val proposal = proposals.findById(proposalId) ?: throw ProposalNotFoundException()
        val request = requests.findById(proposal.requestId) ?: throw RequestNotFoundException()
        if (request.customerId != customerId) throw ProposalNotOwnedException()
        return customerDetails(proposal)
    }

    @Transactional
    fun reject(customerId: UUID, proposalId: UUID): Proposal {
        requireCustomer(customerId)
        val proposal = proposals.findByIdForUpdate(proposalId) ?: throw ProposalNotFoundException()
        val request = requests.findById(proposal.requestId) ?: throw RequestNotFoundException()
        if (request.customerId != customerId) throw ProposalNotOwnedException()
        if (proposal.status == ProposalStatus.REJECTED) return proposal
        if (proposal.status != ProposalStatus.PENDING) throw ProposalNotPendingException()
        val now = clock.instant()
        val saved = proposals.save(proposal.copy(status = ProposalStatus.REJECTED, updatedAt = now, rejectedAt = now))
        activities.save(MarketplaceActivityEvent(UUID.randomUUID(), "PROPOSAL", saved.id, "PROPOSAL_REJECTED", customerId, now))
        notifications.publish(PlatformNotification(saved.providerId, "PROPOSAL_REJECTED", "Proposal not selected",
            "A customer rejected your proposal.", "PROPOSAL", saved.id))
        return saved
    }

    private fun customerDetails(proposal: Proposal): CustomerProposalDetails {
        val request = requests.findById(proposal.requestId) ?: throw RequestNotFoundException()
        return CustomerProposalDetails(proposal, providerEligibility.profile(proposal.providerId),
            blocks.isBlocked(request.customerId, proposal.providerId))
    }
    private fun requireCustomer(id: UUID) {
        if (!identity.hasRole(id, com.skilledservices.platform.identity.domain.AccountRole.CUSTOMER)) throw ProposalNotOwnedException()
    }
    private fun clean(value: String, field: String, min: Int, max: Int) = value.trim().also {
        if (it.length !in min..max) throw InvalidRequestException("$field must contain between $min and $max characters")
    }
}
