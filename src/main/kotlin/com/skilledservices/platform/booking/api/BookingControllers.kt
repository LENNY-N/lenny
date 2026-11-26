package com.skilledservices.platform.booking.api

import com.skilledservices.platform.booking.application.*
import com.skilledservices.platform.booking.domain.BookingSession
import com.skilledservices.platform.marketplace.api.LocalizedCategoryName
import com.skilledservices.platform.marketplace.domain.ServiceCategory
import com.skilledservices.platform.shared.api.PageResponse
import io.swagger.v3.oas.annotations.Operation
import io.swagger.v3.oas.annotations.media.Schema
import io.swagger.v3.oas.annotations.security.SecurityRequirement
import jakarta.validation.Valid
import jakarta.validation.constraints.Size
import jakarta.validation.constraints.Min
import jakarta.validation.constraints.Max
import org.springframework.security.access.prepost.PreAuthorize
import org.springframework.security.core.annotation.AuthenticationPrincipal
import org.springframework.security.oauth2.jwt.Jwt
import org.springframework.web.bind.annotation.*
import java.math.BigDecimal
import java.time.Instant
import java.time.LocalDateTime
import java.time.OffsetDateTime
import java.util.UUID

data class ConfirmBookingRequest(
    val scheduledStart: OffsetDateTime,
    @field:Schema(description = "Optional scheduling override for existing clients. Defaults to one hour after scheduledStart.")
    val scheduledEnd: OffsetDateTime? = null,
    @field:Min(1) @field:Max(12)
    @field:Schema(requiredMode = Schema.RequiredMode.NOT_REQUIRED,
        description = "Optional confirmation of the weekly session count. When supplied it must match the proposal.")
    val weeklyOccurrences: Int? = null,
)
data class CancelBookingRequest(@field:Size(max = 500) val reason: String? = null)
data class BookingStatusHistoryResponse(val fromStatus: String?, val toStatus: String, val actorContext: String, val occurredAt: Instant, val reason: String?)
data class BookingCategoryResponse(val id: UUID, val name: LocalizedCategoryName)
data class CustomerBookingResponse(val id: UUID, val requestId: UUID, val proposalId: UUID, val providerId: UUID,
    val scheduledStart: Instant, val scheduledEnd: Instant, val agreedPrice: BigDecimal, val currency: String,
    val status: String, val generalArea: String, val exactLocation: String?, val description: String, val confirmedAt: Instant,
    val startedAt: Instant?, val providerReportedCompleteAt: Instant?, val completedAt: Instant?, val cancelledAt: Instant?,
    val cancellationReason: String?, val statusHistory: List<BookingStatusHistoryResponse>, val locationUrl: String?, val sessions: List<BookingSession>)
data class ProviderBookingResponse(val id: UUID, val requestId: UUID, val proposalId: UUID, val customerId: UUID,
    val scheduledStart: Instant, val scheduledEnd: Instant, val agreedPrice: BigDecimal, val currency: String,
    val status: String, val generalArea: String, val exactLocation: String?, val customerPhone: String?, val description: String, val confirmedAt: Instant,
    val startedAt: Instant?, val providerReportedCompleteAt: Instant?, val completedAt: Instant?, val cancelledAt: Instant?,
    val cancellationReason: String?, val statusHistory: List<BookingStatusHistoryResponse>,
    val title: String, val customerName: String?, val categoryId: UUID, val category: BookingCategoryResponse?,
    val parentCategory: BookingCategoryResponse?, val scheduledTimeZone: String, val scheduledLocalStart: LocalDateTime, val locationUrl: String?,
    val sessions: List<BookingSession>)

@RestController
@RequestMapping("/api/v1/customers/me")
@PreAuthorize("hasRole('CUSTOMER')")
@SecurityRequirement(name = "bearerAuth")
class CustomerBookingController(private val service: BookingService) {
    @PostMapping("/proposals/{proposalId}/accept")
    @Operation(summary = "Accept a proposal and confirm a booking using the requested start time")
    fun accept(@AuthenticationPrincipal jwt: Jwt, @PathVariable proposalId: UUID, @Valid @RequestBody request: ConfirmBookingRequest) =
        service.confirm(jwt.accountId(), proposalId, ConfirmBookingCommand(request.scheduledStart, request.scheduledEnd, request.weeklyOccurrences)).toCustomerResponse()
    @GetMapping("/bookings") fun list(@AuthenticationPrincipal jwt: Jwt, @RequestParam(required = false) status: com.skilledservices.platform.booking.domain.BookingStatus?,
        @RequestParam(defaultValue="0") page: Int, @RequestParam(defaultValue="20") size: Int) =
        service.listCustomer(jwt.accountId(), status, page, size).map { it.toCustomerResponse() }
    @GetMapping("/bookings/{bookingId}") fun get(@AuthenticationPrincipal jwt: Jwt, @PathVariable bookingId: UUID) = service.getCustomer(jwt.accountId(), bookingId).toCustomerResponse()
    @PostMapping("/bookings/{bookingId}/confirm-completion")
    @Operation(summary = "Confirm provider-reported completion")
    fun confirmCompletion(@AuthenticationPrincipal jwt: Jwt, @PathVariable bookingId: UUID) = service.confirmCompletion(jwt.accountId(), bookingId).toCustomerResponse()
    @PostMapping("/bookings/{bookingId}/cancel")
    @Operation(summary = "Cancel a confirmed Booking before service starts")
    fun cancel(@AuthenticationPrincipal jwt: Jwt, @PathVariable bookingId: UUID, @Valid @RequestBody request: CancelBookingRequest) =
        service.cancelCustomer(jwt.accountId(), bookingId, CancelBookingCommand(request.reason)).toCustomerResponse()
}

@RestController
@RequestMapping("/api/v1/providers/me/bookings")
@PreAuthorize("hasRole('SERVICE_PROVIDER')")
@SecurityRequirement(name = "bearerAuth")
class ProviderBookingController(private val service: BookingService) {
    @GetMapping
    @Operation(summary = "List assigned bookings; current=true limits results to confirmed, in-progress and completion-pending bookings")
    fun list(@AuthenticationPrincipal jwt: Jwt, @RequestParam(required = false) status: com.skilledservices.platform.booking.domain.BookingStatus?,
        @RequestParam(defaultValue="0") page: Int, @RequestParam(defaultValue="20") size: Int,
        @RequestParam(defaultValue="false") current: Boolean) =
        service.listProvider(jwt.accountId(), status, page, size, current).map { it.toProviderResponse() }
    @GetMapping("/{bookingId}") fun get(@AuthenticationPrincipal jwt: Jwt, @PathVariable bookingId: UUID) = service.getProvider(jwt.accountId(), bookingId).toProviderResponse()
    @PostMapping("/{bookingId}/start")
    @Operation(summary = "Start service for a confirmed Booking")
    fun start(@AuthenticationPrincipal jwt: Jwt, @PathVariable bookingId: UUID) = service.startProvider(jwt.accountId(), bookingId).toProviderResponse()
    @PostMapping("/{bookingId}/report-complete")
    @Operation(summary = "Report service work complete for customer confirmation")
    fun reportComplete(@AuthenticationPrincipal jwt: Jwt, @PathVariable bookingId: UUID) = service.reportComplete(jwt.accountId(), bookingId).toProviderResponse()
}

private fun BookingDetails.toCustomerResponse() = CustomerBookingResponse(booking.id, booking.requestId, booking.proposalId, booking.providerId,
    booking.scheduledStart, booking.scheduledEnd, booking.agreedPrice, booking.currency, booking.status.name,
    request.generalArea, request.exactLocation, request.description, booking.confirmedAt, booking.startedAt,
    booking.providerReportedCompleteAt, booking.completedAt, booking.cancelledAt, booking.cancellationReason, history.map { it.toResponse() }, request.locationUrl, sessions)
private fun BookingDetails.toProviderResponse() = ProviderBookingResponse(booking.id, booking.requestId, booking.proposalId, booking.customerId,
    booking.scheduledStart, booking.scheduledEnd, booking.agreedPrice, booking.currency, booking.status.name,
    request.generalArea, request.exactLocation, customerPhone, request.description, booking.confirmedAt, booking.startedAt,
    booking.providerReportedCompleteAt, booking.completedAt, booking.cancelledAt, booking.cancellationReason, history.map { it.toResponse() },
    request.title, customerName, request.categoryId,
    category?.toBookingCategoryResponse(), parentCategory?.toBookingCategoryResponse(), BookingService.ADDIS_ABABA.id,
    LocalDateTime.ofInstant(booking.scheduledStart, BookingService.ADDIS_ABABA), request.locationUrl, sessions)
private fun ServiceCategory.toBookingCategoryResponse() = BookingCategoryResponse(id, LocalizedCategoryName(nameEn, nameAm))
private fun com.skilledservices.platform.booking.domain.BookingStatusHistory.toResponse() = BookingStatusHistoryResponse(
    fromStatus?.name, toStatus.name, actorContext.name, occurredAt, reason)
private fun Jwt.accountId() = UUID.fromString(subject)
private fun <T, R> PageResponse<T>.map(transform: (T) -> R) = PageResponse(items.map(transform), page, size, totalItems, totalPages, hasNext)
