package com.skilledservices.platform.requests.application

import com.skilledservices.platform.feedback.domain.CustomerRating
import com.skilledservices.platform.feedback.domain.CustomerRatingQuery
import com.skilledservices.platform.profiles.application.AddisAbabaDistrict
import com.skilledservices.platform.profiles.application.AddisAbabaDistrictCatalog
import com.skilledservices.platform.profiles.application.ProfilePhotoService
import com.skilledservices.platform.profiles.domain.CustomerProfile
import com.skilledservices.platform.profiles.domain.CustomerProfileStore
import com.skilledservices.platform.profiles.domain.ProfileNotFoundException
import com.skilledservices.platform.requests.domain.ServiceRequest
import com.skilledservices.platform.shared.events.MarketplaceInteractionPolicy
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.util.UUID

data class ProviderCustomerProfile(
    val profile: CustomerProfile,
    val district: AddisAbabaDistrict?,
    val rating: CustomerRating,
)

@Service
@Transactional(readOnly = true)
class ProviderCustomerProfileService(
    private val jobs: ProviderJobService,
    private val invitations: RequestService,
    private val profiles: CustomerProfileStore,
    private val ratings: CustomerRatingQuery,
    private val photos: ProfilePhotoService,
    private val districts: AddisAbabaDistrictCatalog,
    private val interactions: MarketplaceInteractionPolicy,
) {
    fun forJob(providerId: UUID, requestId: UUID) = profile(authorizedCustomer(providerId, jobs.customerRequest(providerId, requestId)))

    fun forInvitation(providerId: UUID, invitationId: UUID) =
        profile(authorizedCustomer(providerId, invitations.invitationCustomerRequest(providerId, invitationId)))

    fun photoForJob(providerId: UUID, requestId: UUID, version: UUID?) =
        photos.downloadCustomer(authorizedCustomer(providerId, jobs.customerRequest(providerId, requestId)), version)

    fun photoForInvitation(providerId: UUID, invitationId: UUID, version: UUID?) =
        photos.downloadCustomer(authorizedCustomer(providerId, invitations.invitationCustomerRequest(providerId, invitationId)), version)

    private fun authorizedCustomer(providerId: UUID, request: ServiceRequest): UUID {
        interactions.requireAllowed(providerId, request.customerId)
        return request.customerId
    }

    private fun profile(customerId: UUID): ProviderCustomerProfile {
        val profile = profiles.findByAccountId(customerId) ?: throw ProfileNotFoundException()
        return ProviderCustomerProfile(profile, districts.findByIdOrLegacyId(profile.serviceAreaId), ratings.ratingForCustomer(customerId))
    }
}
