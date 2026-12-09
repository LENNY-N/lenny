package com.skilledservices.platform.requests.application

import com.skilledservices.platform.communication.domain.UserBlockStore

import com.skilledservices.platform.identity.application.IdentityAccountQuery
import com.skilledservices.platform.identity.domain.AccountRole
import com.skilledservices.platform.marketplace.domain.CategoryInactiveException
import com.skilledservices.platform.marketplace.domain.CategoryNotFoundException
import com.skilledservices.platform.marketplace.domain.ServiceCategoryStore
import com.skilledservices.platform.profiles.application.CustomerEligibilityService
import com.skilledservices.platform.profiles.application.ProviderServiceAreaMatcher
import com.skilledservices.platform.shared.text.TextSearch
import com.skilledservices.platform.profiles.domain.CustomerProfileStore
import com.skilledservices.platform.requests.domain.*
import com.skilledservices.platform.shared.api.PageResponse
import com.skilledservices.platform.shared.storage.ProtectedObject
import com.skilledservices.platform.shared.storage.ProtectedObjectStorage
import com.skilledservices.platform.shared.storage.ProtectedObjectStore
import com.skilledservices.platform.shared.storage.ProtectedUploadPolicy
import com.skilledservices.platform.shared.storage.ProtectedFileContentInspector
import com.skilledservices.platform.shared.events.PlatformNotification
import com.skilledservices.platform.shared.events.PlatformNotificationPort
import com.skilledservices.platform.shared.events.MarketplaceInteractionPolicy
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import org.springframework.transaction.support.TransactionSynchronization
import org.springframework.transaction.support.TransactionSynchronizationManager
import java.math.BigDecimal
import java.net.URI
import java.nio.file.Path
import java.time.Clock
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.util.UUID

data class CreateRequestCommand(
    val type: ServiceRequestType,
    val categoryId: UUID,
    val providerId: UUID?,
    val description: String,
    val generalArea: String,
    val exactLocation: String?,
    val preferredDate: LocalDate,
    val preferredStartTime: LocalTime?,
    val preferredEndTime: LocalTime?,
    val urgency: RequestUrgency?,
    val budgetMin: BigDecimal?,
    val budgetMax: BigDecimal?,
    val specialInstructions: String?,
    val title: String? = null,
    val locationUrl: String? = null,
)

data class UpdateRequestCommand(
    val description: String?, val generalArea: String?, val exactLocation: String?, val preferredDate: LocalDate?,
    val preferredStartTime: LocalTime?, val preferredEndTime: LocalTime?, val urgency: RequestUrgency?,
    val budgetMin: BigDecimal?, val budgetMax: BigDecimal?, val specialInstructions: String?,
    val title: String? = null,
    val locationUrl: String? = null,
)

data class AttachmentUpload(val originalFilename: String, val contentType: String, val content: ByteArray)
data class RequestDetails(val request: ServiceRequest, val invitation: DirectInvitation?, val attachments: List<RequestAttachment>,
    val isBlocked: Boolean = false)
data class ProviderInvitationDetails(val invitation: DirectInvitation, val request: ServiceRequest,
    val attachments: List<RequestAttachment>, val customerName: String?, val myProposal: Proposal?, val isBlocked: Boolean = false)
data class RequestAttachmentDownload(val originalFilename: String, val contentType: String, val content: ByteArray)

@Service
class RequestService(
    private val requests: ServiceRequestStore,
    private val invitations: InvitationStore,
    private val attachments: RequestAttachmentStore,
    private val categories: ServiceCategoryStore,
    private val customerEligibility: CustomerEligibilityService,
    private val customerProfiles: CustomerProfileStore,
    private val proposals: ProposalStore,
    private val identity: IdentityAccountQuery,
    private val protectedObjects: ProtectedObjectStore,
    private val storage: ProtectedObjectStorage,
    private val uploadPolicy: ProtectedUploadPolicy,
    private val activities: MarketplaceActivityStore,
    private val providerRequestEligibility: ProviderRequestEligibility,
    private val serviceAreas: ProviderServiceAreaMatcher,
    private val notifications: PlatformNotificationPort,
    private val interactionPolicy: MarketplaceInteractionPolicy,
    private val clock: Clock,
    private val blocks: UserBlockStore,
) {
    @Transactional
    fun create(customerId: UUID, command: CreateRequestCommand): RequestDetails {
        requireCustomer(customerId)
        if (!customerEligibility.canCreateMarketplaceRequest(customerId)) throw CustomerNotEligibleException()
        validate(command)
        val category = categories.findById(command.categoryId) ?: throw CategoryNotFoundException()
        if (!category.active) throw CategoryInactiveException()
        if (command.type == ServiceRequestType.DIRECT_INVITATION) {
            interactionPolicy.requireAllowed(customerId, command.providerId!!)
            providerRequestEligibility.requireMarketplace(command.providerId)
            if (!providerRequestEligibility.offersActiveCategory(command.providerId, category)) throw ProviderNotEligibleException()
            requests.lockCustomerSelection(customerId)
        }
        val now = clock.instant()
        val request = requests.save(
            ServiceRequest(
                UUID.randomUUID(), customerId, command.type,
                if (command.type == ServiceRequestType.DIRECT_INVITATION) ServiceRequestStatus.OPEN else ServiceRequestStatus.DRAFT,
                command.categoryId, command.providerId,
                command.description.trim(), command.generalArea.trim(), command.exactLocation.trimmedNonBlank(), command.preferredDate,
                command.preferredStartTime, command.preferredEndTime, command.urgency, command.budgetMin, command.budgetMax,
                command.specialInstructions?.trim()?.takeIf { it.isNotEmpty() }, now, now, null,
                command.title?.trim(),
                command.locationUrl.trimmedNonBlank(),
            ),
        )
        val invitation = if (command.type == ServiceRequestType.DIRECT_INVITATION) {
            invitations.save(DirectInvitation(UUID.randomUUID(), request.id, command.providerId!!, InvitationStatus.PENDING, now, now)).also {
                activities.save(MarketplaceActivityEvent(UUID.randomUUID(), "INVITATION", it.id, "INVITATION_SENT", customerId, now))
                notifications.publish(PlatformNotification(it.providerId, "INVITATION_RECEIVED", "Invitation received",
                    "A customer invited you to a service request.", "INVITATION", it.id))
            }
        } else null
        return RequestDetails(request, invitation, emptyList())
    }

    @Transactional(readOnly = true)
    fun listForCustomer(customerId: UUID, page: Int, size: Int, query: String? = null): PageResponse<RequestDetails> {
        requireCustomer(customerId)
        requirePage(page, size)
        val search = TextSearch(query)
        val categoryMap = if (search.enabled) categories.findAll().associateBy { it.id } else emptyMap()
        val all = requests.findByCustomerId(customerId).filter {
            it.matchesSearch(search, serviceAreas, categoryMap, includeExactLocation = true)
        }
        val from = (page.toLong() * size).coerceAtMost(all.size.toLong()).toInt()
        val to = (from + size).coerceAtMost(all.size)
        val pages = if (all.isEmpty()) 0 else (all.size + size - 1) / size
        return PageResponse(all.subList(from, to).map(::details), page, size, all.size.toLong(), pages, to < all.size)
    }

    @Transactional(readOnly = true)
    fun getForCustomer(customerId: UUID, requestId: UUID): RequestDetails {
        requireCustomer(customerId)
        val request = requests.findById(requestId) ?: throw RequestNotFoundException()
        if (request.customerId != customerId) throw RequestNotOwnedException()
        return details(request)
    }

    @Transactional
    fun update(customerId: UUID, requestId: UUID, command: UpdateRequestCommand): RequestDetails {
        requireCustomer(customerId)
        val existing = requests.findByIdForUpdate(requestId) ?: throw RequestNotFoundException()
        if (existing.customerId != customerId) throw RequestNotOwnedException()
        if (existing.status !in setOf(ServiceRequestStatus.DRAFT, ServiceRequestStatus.AWAITING_POSTING_FEE)) {
            throw InvalidRequestStateException("Only draft or awaiting-fee requests can be edited")
        }
        val updatedCommand = CreateRequestCommand(
            existing.type, existing.categoryId, existing.providerId,
            command.description ?: existing.description, command.generalArea ?: existing.generalArea,
            command.exactLocation ?: existing.exactLocation, command.preferredDate ?: existing.preferredDate,
            command.preferredStartTime ?: existing.preferredStartTime, command.preferredEndTime ?: existing.preferredEndTime,
            command.urgency ?: existing.urgency, command.budgetMin ?: existing.budgetMin,
            command.budgetMax ?: existing.budgetMax, command.specialInstructions ?: existing.specialInstructions,
            command.title ?: existing.title,
            command.locationUrl ?: existing.locationUrl,
        )
        validate(updatedCommand)
        val now = clock.instant()
        val saved = requests.save(
            existing.copy(
                status = if (existing.status == ServiceRequestStatus.AWAITING_POSTING_FEE) ServiceRequestStatus.DRAFT else existing.status,
                description = updatedCommand.description.trim(), generalArea = updatedCommand.generalArea.trim(),
                exactLocation = updatedCommand.exactLocation.trimmedNonBlank(), preferredDate = updatedCommand.preferredDate,
                preferredStartTime = updatedCommand.preferredStartTime, preferredEndTime = updatedCommand.preferredEndTime,
                urgency = updatedCommand.urgency, budgetMin = updatedCommand.budgetMin, budgetMax = updatedCommand.budgetMax,
                specialInstructions = updatedCommand.specialInstructions?.trim()?.takeIf { it.isNotEmpty() }, updatedAt = now,
                title = updatedCommand.title?.trim(),
                locationUrl = updatedCommand.locationUrl.trimmedNonBlank(),
            ),
        )
        return details(saved)
    }

    @Transactional
    fun requestPublication(customerId: UUID, requestId: UUID): RequestDetails {
        val request = ownedForUpdate(customerId, requestId)
        if (request.type != ServiceRequestType.JOB_POSTING) throw InvalidRequestTypeException("Only Job Postings require publication")
        if (request.status != ServiceRequestStatus.DRAFT) throw InvalidRequestStateException("Only a draft can request publication")
        return details(requests.save(request.copy(status = ServiceRequestStatus.AWAITING_POSTING_FEE, updatedAt = clock.instant())))
    }

    @Transactional
    fun cancel(customerId: UUID, requestId: UUID): RequestDetails {
        val request = ownedForUpdate(customerId, requestId)
        if (request.status == ServiceRequestStatus.CANCELLED || request.status == ServiceRequestStatus.PROVIDER_SELECTED ||
            (request.status == ServiceRequestStatus.OPEN && request.type != ServiceRequestType.DIRECT_INVITATION)) {
            throw InvalidRequestStateException("Request cannot be cancelled in its current state")
        }
        val invitation = invitations.findByRequestId(request.id)
        if (request.type == ServiceRequestType.DIRECT_INVITATION && invitation?.status != InvitationStatus.PENDING) {
            throw InvalidRequestStateException("Only a pending Direct Invitation can be withdrawn")
        }
        val now = clock.instant()
        val saved = requests.save(request.copy(status = ServiceRequestStatus.CANCELLED, cancelledAt = now, updatedAt = now))
        invitation?.let {
            invitations.save(it.copy(status = InvitationStatus.WITHDRAWN, updatedAt = now))
            activities.save(MarketplaceActivityEvent(UUID.randomUUID(), "INVITATION", it.id, "INVITATION_WITHDRAWN", customerId, now))
            notifications.publish(PlatformNotification(it.providerId, "INVITATION_WITHDRAWN", "Invitation withdrawn",
                "A customer withdrew a service invitation.", "INVITATION", it.id))
        }
        return details(saved)
    }

    @Transactional
    fun uploadAttachment(customerId: UUID, requestId: UUID, upload: AttachmentUpload): RequestAttachment {
        val request = ownedForUpdate(customerId, requestId)
        if (request.status == ServiceRequestStatus.CANCELLED) throw InvalidRequestStateException("Cannot attach files to a cancelled request")
        validateUpload(upload)
        val now = clock.instant()
        val objectId = UUID.randomUUID()
        val storageKey = "requests/${request.id}/$objectId"
        storage.put(storageKey, upload.content, upload.contentType)
        registerRollbackCleanup(storageKey)
        protectedObjects.save(ProtectedObject(objectId, storageKey, customerId, now))
        return attachments.save(RequestAttachment(UUID.randomUUID(), request.id, safeFilename(upload.originalFilename), upload.contentType.lowercase(), upload.content.size.toLong(), objectId, now))
    }

    @Transactional(readOnly = true)
    fun listForProvider(providerId: UUID, page: Int, size: Int, query: String? = null): PageResponse<ProviderInvitationDetails> {
        requireProvider(providerId)
        requirePage(page, size)
        val search = TextSearch(query)
        val owned = invitations.findByProviderId(providerId)
        val matchingRequests = if (search.enabled && owned.isNotEmpty()) {
            val categoryMap = categories.findAll().associateBy { it.id }
            requests.findByIds(owned.map { it.requestId }.toSet())
                .filter { it.matchesSearch(search, serviceAreas, categoryMap) }.associateBy { it.id }
        } else emptyMap()
        val all = if (search.enabled) owned.filter { it.requestId in matchingRequests } else owned
        val from = (page.toLong() * size).coerceAtMost(all.size.toLong()).toInt()
        val to = (from + size).coerceAtMost(all.size)
        val pages = if (all.isEmpty()) 0 else (all.size + size - 1) / size
        val pageInvitations = all.subList(from, to)
        val providerProposals = proposals.findByProviderAndRequests(providerId, pageInvitations.map { it.requestId }.toSet())
        val items = pageInvitations.map { invitation ->
            val request = matchingRequests[invitation.requestId]
                ?: requests.findById(invitation.requestId) ?: throw RequestNotFoundException()
            providerInvitationDetails(invitation, request, providerProposals[request.id])
        }
        return PageResponse(items, page, size, all.size.toLong(), pages, to < all.size)
    }

    @Transactional(readOnly = true)
    fun getForProvider(providerId: UUID, invitationId: UUID): ProviderInvitationDetails {
        val (invitation, request) = visibleInvitation(providerId, invitationId)
        return providerInvitationDetails(invitation, request, proposals.findByRequestAndProvider(request.id, providerId))
    }

    @Transactional(readOnly = true)
    fun invitationCustomerRequest(providerId: UUID, invitationId: UUID): ServiceRequest =
        visibleInvitation(providerId, invitationId).second

    private fun visibleInvitation(providerId: UUID, invitationId: UUID): Pair<DirectInvitation, ServiceRequest> {
        requireProvider(providerId)
        val invitation = invitations.findById(invitationId) ?: throw InvitationNotFoundException()
        if (invitation.providerId != providerId) throw InvitationNotFoundException()
        val request = requests.findById(invitation.requestId) ?: throw RequestNotFoundException()
        return invitation to request
    }

    private fun providerInvitationDetails(invitation: DirectInvitation, request: ServiceRequest, proposal: Proposal?): ProviderInvitationDetails {
        val blocked = blocks.existsEitherDirection(invitation.providerId, request.customerId)
        return ProviderInvitationDetails(invitation.forInteraction(request, blocked), request, attachments.findByRequestId(request.id),
            customerProfiles.findByAccountId(request.customerId)?.fullName?.takeIf(String::isNotBlank), proposal, blocked)
    }

    @Transactional(readOnly = true)
    fun downloadAttachment(requesterId: UUID, attachmentId: UUID): RequestAttachmentDownload {
        val attachment = attachments.findById(attachmentId) ?: throw RequestNotFoundException()
        val request = requests.findById(attachment.requestId) ?: throw RequestNotFoundException()
        val invitedProvider = invitations.findByRequestId(request.id)?.providerId == requesterId
        val eligibleJobProvider = request.type == ServiceRequestType.JOB_POSTING && request.status == ServiceRequestStatus.OPEN &&
            providerRequestEligibility.isEligibleFor(requesterId, request)
        val admin = identity.hasRole(requesterId, AccountRole.ADMIN)
        if (request.customerId != requesterId && !invitedProvider && !eligibleJobProvider && !admin) throw AttachmentAccessDeniedException()
        val protectedObject = protectedObjects.findById(attachment.protectedObjectId) ?: throw RequestNotFoundException()
        if (protectedObject.createdBy != request.customerId) throw RequestNotFoundException()
        return RequestAttachmentDownload(attachment.originalFilename, attachment.contentType, storage.get(protectedObject.storageKey))
    }

    private fun ownedForUpdate(customerId: UUID, requestId: UUID): ServiceRequest {
        requireCustomer(customerId)
        val request = requests.findByIdForUpdate(requestId) ?: throw RequestNotFoundException()
        if (request.customerId != customerId) throw RequestNotOwnedException()
        return request
    }

    private fun details(request: ServiceRequest): RequestDetails {
        val blocked = request.providerId?.let { blocks.existsEitherDirection(request.customerId, it) } == true
        return RequestDetails(request, invitations.findByRequestId(request.id)?.forInteraction(request, blocked),
            attachments.findByRequestId(request.id), blocked)
    }
    private fun requireCustomer(id: UUID) { if (!identity.hasRole(id, AccountRole.CUSTOMER)) throw RequestNotOwnedException() }
    private fun requireProvider(id: UUID) { if (!identity.hasRole(id, AccountRole.SERVICE_PROVIDER)) throw InvitationNotFoundException() }
    private fun requirePage(page: Int, size: Int) { if (page < 0 || size !in 1..100) throw InvalidRequestException("page must be non-negative and size must be between 1 and 100") }

    private fun validate(command: CreateRequestCommand) {
        if (command.type == ServiceRequestType.DIRECT_INVITATION && command.providerId == null) throw InvalidRequestTypeException("Direct Invitation requires providerId")
        if (command.type == ServiceRequestType.JOB_POSTING && command.providerId != null) throw InvalidRequestTypeException("Job Posting must not specify providerId")
        cleanRequired(command.description, "description", 10, 4000)
        cleanRequired(command.generalArea, "generalArea", 2, 160)
        command.title?.let { cleanRequired(it, "title", 2, 160) }
        val address = command.exactLocation.trimmedNonBlank()
        val locationUrl = command.locationUrl.trimmedNonBlank()
        if (address == null && locationUrl == null) throw InvalidRequestException("An exactLocation or locationUrl is required")
        address?.let { cleanRequired(it, "exactLocation", 5, 1000) }
        locationUrl?.let(::validateLocationUrl)
        if (command.preferredDate.isBefore(LocalDate.now(clock.withZone(ZoneId.of("Africa/Addis_Ababa"))))) throw InvalidServiceDateException()
        if ((command.preferredStartTime == null) != (command.preferredEndTime == null) || (command.preferredStartTime != null && command.preferredStartTime >= command.preferredEndTime)) throw InvalidRequestException("Preferred start time must be before end time")
        if (command.budgetMin?.signum() == -1 || command.budgetMax?.signum() == -1 || (command.budgetMin != null && command.budgetMax != null && command.budgetMin > command.budgetMax)) throw InvalidBudgetRangeException()
        if (command.budgetMin?.scale()?.let { it > 2 } == true || command.budgetMax?.scale()?.let { it > 2 } == true) throw InvalidBudgetRangeException()
        command.specialInstructions?.let { if (it.length > 4000) throw InvalidRequestException("specialInstructions must not exceed 4000 characters") }
    }

    private fun validateLocationUrl(value: String) {
        val uri = runCatching { URI(value) }.getOrNull()
        if (value.length > 2048 || uri?.scheme?.lowercase() != "https" || uri.userInfo != null ||
            uri.port !in listOf(-1, 443) || !uri.isGoogleMapsLink()) {
            throw InvalidRequestException("locationUrl must be an HTTPS Google Maps link")
        }
    }

    private fun URI.isGoogleMapsLink(): Boolean {
        val urlPath = path ?: return false
        if (urlPath.split('/').any { it == "." || it == ".." }) return false
        return when (host?.lowercase()) {
            "maps.app.goo.gl" -> urlPath.trim('/').isNotEmpty()
            "goo.gl" -> urlPath.startsWith("/maps/") && urlPath.removePrefix("/maps/").isNotBlank()
            "google.com", "www.google.com" -> urlPath == "/maps" || urlPath.startsWith("/maps/")
            "maps.google.com" -> urlPath.isEmpty() || urlPath == "/" || urlPath == "/maps" || urlPath.startsWith("/maps/")
            else -> false
        }
    }

    private fun String?.trimmedNonBlank() = this?.trim()?.takeIf(String::isNotEmpty)

    private fun validateUpload(upload: AttachmentUpload) {
        if (upload.content.isEmpty()) throw InvalidRequestException("Attachment cannot be empty")
        if (upload.content.size.toLong() > uploadPolicy.maxFileSizeBytes) throw RequestAttachmentTooLargeException(uploadPolicy.maxFileSizeBytes)
        if (upload.contentType.lowercase() !in uploadPolicy.allowedContentTypes.map(String::lowercase)) throw UnsupportedRequestAttachmentTypeException(upload.contentType)
        if (!ProtectedFileContentInspector.matches(upload.contentType, upload.content)) {
            throw InvalidRequestException("Attachment content does not match its declared file type")
        }
        safeFilename(upload.originalFilename)
    }

    private fun safeFilename(filename: String): String = runCatching { Path.of(filename).fileName.toString() }.getOrDefault("").trim().also {
        if (it.isEmpty() || it.length > 255 || it.contains('\u0000')) throw InvalidRequestException("Attachment filename is invalid")
    }
    private fun cleanRequired(value: String, field: String, min: Int, max: Int) { if (value.trim().length !in min..max) throw InvalidRequestException("$field must contain between $min and $max characters") }
    private fun registerRollbackCleanup(storageKey: String) {
        if (!TransactionSynchronizationManager.isSynchronizationActive()) return
        TransactionSynchronizationManager.registerSynchronization(object : TransactionSynchronization {
            override fun afterCompletion(status: Int) { if (status == TransactionSynchronization.STATUS_ROLLED_BACK) runCatching { storage.delete(storageKey) } }
        })
    }
}

private fun DirectInvitation.forInteraction(request: ServiceRequest, blocked: Boolean): DirectInvitation =
    if (blocked && request.status == ServiceRequestStatus.OPEN && status in setOf(InvitationStatus.PENDING, InvitationStatus.ACCEPTED))
        copy(status = InvitationStatus.UNAVAILABLE) else this
