package com.skilledservices.platform.feedback.api

import com.skilledservices.platform.feedback.application.*
import com.skilledservices.platform.feedback.domain.*
import com.skilledservices.platform.identity.domain.AccountRole
import com.skilledservices.platform.profiles.api.profilePhotoResponse
import io.swagger.v3.oas.annotations.Operation
import com.skilledservices.platform.shared.api.PageResponse
import io.swagger.v3.oas.annotations.security.SecurityRequirement
import jakarta.validation.Valid
import jakarta.validation.constraints.Max
import jakarta.validation.constraints.Min
import jakarta.validation.constraints.Size
import org.springframework.http.CacheControl
import org.springframework.http.HttpHeaders
import org.springframework.http.HttpStatus
import org.springframework.http.ResponseEntity
import org.springframework.security.access.prepost.PreAuthorize
import org.springframework.security.core.annotation.AuthenticationPrincipal
import org.springframework.security.oauth2.jwt.Jwt
import org.springframework.web.bind.annotation.*
import java.time.Instant
import java.util.UUID

data class SubmitFeedbackRequest(@field:Min(1) @field:Max(5) val rating: Int,
    @field:Size(max = 2000) val comment: String? = null)
data class ModerateFeedbackRequest(val visible: Boolean, @field:Size(max = 1000) val reason: String? = null)
private const val MY_REVIEWS_PATH = "/api/v1/me/reviews"
private const val REVIEWER_PHOTO_PATH = "/{feedbackId}/reviewer-photo"

data class FeedbackReviewerResponse(val role: AccountRole, val displayName: String?, val profilePhotoUrl: String?)
data class FeedbackResponse(val id: UUID, val bookingId: UUID, val direction: FeedbackDirection, val rating: Int,
    val comment: String?, val visible: Boolean, val createdAt: Instant, val reviewer: FeedbackReviewerResponse?)
data class PublicProviderReviewResponse(val id: UUID, val rating: Int, val comment: String?,
    val reviewerLabel: String = "Verified customer", val createdAt: Instant,
    val customerId: UUID? = null, val reviewer: FeedbackReviewerResponse? = null,
) {
    val customerName: String? get() = reviewer?.displayName
    val reviewerName: String? get() = reviewer?.displayName
    val profilePhotoUrl: String? get() = reviewer?.profilePhotoUrl
}
data class CustomerReviewResponse(val id: UUID, val rating: Int, val comment: String?,
    val reviewerLabel: String = "Service provider", val createdAt: Instant, val reviewer: FeedbackReviewerResponse?,
    val providerId: UUID? = null,
) {
    val providerName: String? get() = reviewer?.displayName
    val reviewerName: String? get() = reviewer?.displayName
    val profilePhotoUrl: String? get() = reviewer?.profilePhotoUrl
}
data class AdminFeedbackResponse(val id: UUID, val bookingId: UUID, val raterAccountId: UUID, val rateeAccountId: UUID,
    val direction: FeedbackDirection, val rating: Int, val comment: String?, val visible: Boolean,
    val moderationReason: String?, val moderatedBy: UUID?, val moderatedAt: Instant?, val createdAt: Instant)

@RestController
@RequestMapping("/api/v1/customers/me/bookings")
@PreAuthorize("hasRole('CUSTOMER')")
@SecurityRequirement(name = "bearerAuth")
class CustomerFeedbackController(private val service: FeedbackService) {
    @PostMapping("/{bookingId}/provider-feedback") @ResponseStatus(HttpStatus.CREATED)
    fun submit(@AuthenticationPrincipal jwt: Jwt, @PathVariable bookingId: UUID, @Valid @RequestBody request: SubmitFeedbackRequest) =
        service.customerToProvider(jwt.accountId(), bookingId, SubmitFeedbackCommand(request.rating, request.comment)).toResponse()
}

@RestController
@RequestMapping("/api/v1/providers/me/bookings")
@PreAuthorize("hasRole('SERVICE_PROVIDER')")
@SecurityRequirement(name = "bearerAuth")
class ProviderFeedbackController(private val service: FeedbackService) {
    @PostMapping("/{bookingId}/customer-feedback") @ResponseStatus(HttpStatus.CREATED)
    fun submit(@AuthenticationPrincipal jwt: Jwt, @PathVariable bookingId: UUID, @Valid @RequestBody request: SubmitFeedbackRequest) =
        service.providerToCustomer(jwt.accountId(), bookingId, SubmitFeedbackCommand(request.rating, request.comment)).toResponse()
}

@RestController
@RequestMapping("/api/v1/providers/{providerId}/reviews")
class PublicProviderReviewController(private val service: FeedbackService) {
    @GetMapping
    @Operation(summary = "List visible provider reviews",
        description = "A bearer token enables reviewer details for signed-in customers browsing a discoverable provider, the reviewed provider, and each review's author.")
    fun list(@AuthenticationPrincipal jwt: Jwt?, @PathVariable providerId: UUID,
        @RequestParam(defaultValue = "0") page: Int, @RequestParam(defaultValue = "20") size: Int):
        ResponseEntity<PageResponse<PublicProviderReviewResponse>> {
        val reviews = service.publicProviderReviews(providerId, page, size, jwt?.accountId()).map { it.toPublicResponse() }
        return ResponseEntity.ok().varyBy(HttpHeaders.AUTHORIZATION).cacheControl(CacheControl.noStore()).body(reviews)
    }
}

@RestController
@RequestMapping("/api/v1/customers/{customerId}/reviews")
@PreAuthorize("hasAnyRole('CUSTOMER', 'SERVICE_PROVIDER')")
@SecurityRequirement(name = "bearerAuth")
class CustomerReviewController(private val service: FeedbackService) {
    @GetMapping
    @Operation(summary = "List visible customer reviews for the customer or a provider with a marketplace relationship")
    fun list(@AuthenticationPrincipal jwt: Jwt, @PathVariable customerId: UUID,
        @RequestParam(defaultValue = "0") page: Int, @RequestParam(defaultValue = "20") size: Int) =
        service.customerReviews(jwt.accountId(), customerId, page, size).map { it.toCustomerReviewResponse() }
}

@RestController
@RequestMapping(MY_REVIEWS_PATH)
@PreAuthorize("hasAnyRole('CUSTOMER', 'SERVICE_PROVIDER')")
@SecurityRequirement(name = "bearerAuth")
class ReceivedReviewController(private val service: FeedbackService) {
    @GetMapping
    @Operation(summary = "List visible reviews received by the signed-in customer or provider")
    fun list(@AuthenticationPrincipal jwt: Jwt, @RequestParam(defaultValue = "0") page: Int,
        @RequestParam(defaultValue = "20") size: Int) =
        service.receivedReviews(jwt.accountId(), page, size).map { it.toResponse() }

    @GetMapping(REVIEWER_PHOTO_PATH)
    @Operation(summary = "Download a reviewer photo for an authorized review participant")
    fun reviewerPhoto(@AuthenticationPrincipal jwt: Jwt, @PathVariable feedbackId: UUID,
        @RequestParam(name = "v", required = false) version: UUID?) =
        profilePhotoResponse(service.reviewerPhoto(jwt.accountId(), feedbackId, version), publicCache = false)
}

@RestController
@RequestMapping("/api/v1/admin/feedback")
@PreAuthorize("hasRole('ADMIN')")
@SecurityRequirement(name = "bearerAuth")
class AdminFeedbackController(private val service: FeedbackService) {
    @GetMapping fun list(@RequestParam(defaultValue = "0") page: Int, @RequestParam(defaultValue = "20") size: Int) =
        service.adminList(page, size).map { it.toAdminResponse() }
    @PostMapping("/{feedbackId}/moderation")
    fun moderate(@AuthenticationPrincipal jwt: Jwt, @PathVariable feedbackId: UUID,
        @Valid @RequestBody request: ModerateFeedbackRequest) =
        service.moderate(jwt.accountId(), feedbackId, ModerateFeedbackCommand(request.visible, request.reason)).toAdminResponse()
}

private fun FeedbackWithReviewer.toResponse() = with(feedback) {
    FeedbackResponse(id, bookingId, direction, rating, comment, visible, createdAt, reviewer?.toResponse(id))
}
private fun FeedbackWithReviewer.toCustomerReviewResponse() = with(feedback) {
    CustomerReviewResponse(id, rating, comment, createdAt = createdAt,
        reviewer = reviewer?.toResponse(id), providerId = reviewer?.accountId)
}
private fun FeedbackReviewer.toResponse(feedbackId: UUID): FeedbackReviewerResponse {
    val role = when (direction) {
        FeedbackDirection.CUSTOMER_TO_PROVIDER -> AccountRole.CUSTOMER
        FeedbackDirection.PROVIDER_TO_CUSTOMER -> AccountRole.SERVICE_PROVIDER
    }
    val photoUrl = photoObjectId?.let { version ->
        MY_REVIEWS_PATH + REVIEWER_PHOTO_PATH.replace("{feedbackId}", feedbackId.toString()) + "?v=$version"
    }
    return FeedbackReviewerResponse(role, displayName, photoUrl)
}
private fun FeedbackWithReviewer.toPublicResponse() = with(feedback) {
    PublicProviderReviewResponse(id, rating, comment, createdAt = createdAt,
        customerId = reviewer?.accountId, reviewer = reviewer?.toResponse(id))
}
private fun BookingFeedback.toAdminResponse() = AdminFeedbackResponse(id, bookingId, raterAccountId, rateeAccountId,
    direction, rating, comment, visible, moderationReason, moderatedBy, moderatedAt, createdAt)
private fun Jwt.accountId() = UUID.fromString(subject)
private fun <T, R> PageResponse<T>.map(transform: (T) -> R) = PageResponse(items.map(transform), page, size, totalItems, totalPages, hasNext)
