package com.skilledservices.platform.requests.api

import com.fasterxml.jackson.annotation.JsonInclude
import com.skilledservices.platform.profiles.api.DistrictResponse
import com.skilledservices.platform.profiles.api.accountId
import com.skilledservices.platform.profiles.api.profilePhotoResponse
import com.skilledservices.platform.profiles.api.toResponse
import com.skilledservices.platform.profiles.domain.Gender
import com.skilledservices.platform.requests.application.ProviderCustomerProfile
import com.skilledservices.platform.requests.application.ProviderCustomerProfileService
import io.swagger.v3.oas.annotations.security.SecurityRequirement
import org.springframework.security.access.prepost.PreAuthorize
import org.springframework.security.core.annotation.AuthenticationPrincipal
import org.springframework.security.oauth2.jwt.Jwt
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RequestParam
import org.springframework.web.bind.annotation.RestController
import java.util.UUID

internal object ProviderCustomerProfileUrls {
    fun job(id: UUID) = "/api/v1/providers/me/jobs/$id/customer"
    fun invitation(id: UUID) = "/api/v1/providers/me/invitations/$id/customer"
}

data class ProviderCustomerProfileResponse(
    val customerId: UUID,
    val fullName: String,
    @get:JsonInclude(JsonInclude.Include.ALWAYS)
    val gender: Gender?,
    val generalArea: String,
    val district: DistrictResponse?,
    @get:JsonInclude(JsonInclude.Include.ALWAYS)
    val profilePhotoUrl: String?,
    @get:JsonInclude(JsonInclude.Include.ALWAYS)
    val averageRating: Double?,
    val reviewCount: Long,
)

@RestController
@RequestMapping("/api/v1/providers/me")
@PreAuthorize("hasRole('SERVICE_PROVIDER')")
@SecurityRequirement(name = "bearerAuth")
class ProviderCustomerProfileController(private val service: ProviderCustomerProfileService) {
    @GetMapping("/jobs/{requestId}/customer")
    fun job(@AuthenticationPrincipal jwt: Jwt, @PathVariable requestId: UUID) =
        service.forJob(jwt.accountId(), requestId).toResponse(ProviderCustomerProfileUrls.job(requestId))

    @GetMapping("/invitations/{invitationId}/customer")
    fun invitation(@AuthenticationPrincipal jwt: Jwt, @PathVariable invitationId: UUID) =
        service.forInvitation(jwt.accountId(), invitationId).toResponse(ProviderCustomerProfileUrls.invitation(invitationId))

    @GetMapping("/jobs/{requestId}/customer/profile-photo")
    fun jobPhoto(@AuthenticationPrincipal jwt: Jwt, @PathVariable requestId: UUID, @RequestParam(name = "v", required = false) version: UUID?) =
        profilePhotoResponse(service.photoForJob(jwt.accountId(), requestId, version), publicCache = false)

    @GetMapping("/invitations/{invitationId}/customer/profile-photo")
    fun invitationPhoto(@AuthenticationPrincipal jwt: Jwt, @PathVariable invitationId: UUID, @RequestParam(name = "v", required = false) version: UUID?) =
        profilePhotoResponse(service.photoForInvitation(jwt.accountId(), invitationId, version), publicCache = false)
}

private fun ProviderCustomerProfile.toResponse(url: String) = ProviderCustomerProfileResponse(
    profile.accountId, profile.fullName, profile.gender, profile.serviceAreaName, district?.toResponse(),
    profile.profilePhotoObjectId?.let { "$url/profile-photo?v=$it" }, rating.averageRating, rating.reviewCount,
)
