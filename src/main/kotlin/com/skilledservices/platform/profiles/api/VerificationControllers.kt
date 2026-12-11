package com.skilledservices.platform.profiles.api

import com.skilledservices.platform.profiles.application.VerificationTrustService
import com.skilledservices.platform.profiles.domain.MarketplaceSubjectType
import com.skilledservices.platform.profiles.domain.MarketplaceVerificationStatus
import io.swagger.v3.oas.annotations.Operation
import io.swagger.v3.oas.annotations.headers.Header
import io.swagger.v3.oas.annotations.media.Content
import io.swagger.v3.oas.annotations.media.Encoding
import io.swagger.v3.oas.annotations.media.Schema
import io.swagger.v3.oas.annotations.responses.ApiResponse
import io.swagger.v3.oas.annotations.security.SecurityRequirement
import io.swagger.v3.oas.annotations.tags.Tag
import jakarta.servlet.http.HttpServletRequest
import jakarta.validation.Valid
import org.springframework.http.ContentDisposition
import org.springframework.http.CacheControl
import org.springframework.http.HttpHeaders
import org.springframework.http.MediaType
import org.springframework.http.ProblemDetail
import org.springframework.http.ResponseEntity
import org.springframework.security.access.prepost.PreAuthorize
import org.springframework.security.core.annotation.AuthenticationPrincipal
import org.springframework.security.oauth2.jwt.Jwt
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RequestParam
import org.springframework.web.bind.annotation.RequestPart
import org.springframework.web.bind.annotation.RestController
import org.springframework.web.bind.annotation.PutMapping
import org.springframework.web.multipart.MultipartFile
import java.nio.charset.StandardCharsets
import java.util.UUID

private const val KYC_MULTIPART = "Send exactly one application/json metadata part and repeated binary files parts in matching order. " +
    "Other parts are rejected. " +
    "Requires identity-front and SELFIE (identifier selfie). Send identity-back according to the document policy. " +
    "Identity files must be JPEG/PNG. Limit: 5 MiB per file, 10 files, 51 MiB per multipart request by default."

@RestController
@RequestMapping("/api/v1/customers/me/verification")
@PreAuthorize("hasRole('CUSTOMER')")
@SecurityRequirement(name = "bearerAuth")
@Tag(name = "Customer verification")
class CustomerVerificationController(private val service: VerificationTrustService) {
    @GetMapping
    @Operation(summary = "Get the current customer's marketplace-verification state")
    fun get(@AuthenticationPrincipal jwt: Jwt) =
        service.getForCurrent(jwt.accountId(), MarketplaceSubjectType.CUSTOMER).toResponse(false)

    @PostMapping("/submissions", consumes = [MediaType.MULTIPART_FORM_DATA_VALUE])
    @Operation(
        summary = "Submit customer verification evidence",
        description = KYC_MULTIPART,
        requestBody = io.swagger.v3.oas.annotations.parameters.RequestBody(
            required = true,
            content = [io.swagger.v3.oas.annotations.media.Content(mediaType = MediaType.MULTIPART_FORM_DATA_VALUE,
                encoding = [Encoding(name = "metadata", contentType = MediaType.APPLICATION_JSON_VALUE)])],
        ),
    )
    @ApiResponse(responseCode = "200", description = "Verification submission is pending review")
    @ApiResponse(responseCode = "400", description = "Invalid verification evidence or multipart request",
        content = [Content(mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE, schema = Schema(implementation = ProblemDetail::class))])
    @ApiResponse(responseCode = "409", description = "Verification cannot be submitted in its current state",
        content = [Content(mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE, schema = Schema(implementation = ProblemDetail::class))])
    @ApiResponse(responseCode = "413", description = "Evidence file or multipart request exceeds its size limit",
        content = [Content(mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE, schema = Schema(implementation = ProblemDetail::class))])
    @ApiResponse(responseCode = "415", description = "Unsupported request, metadata, or evidence media type",
        content = [Content(mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE, schema = Schema(implementation = ProblemDetail::class))])
    fun submit(
        @AuthenticationPrincipal jwt: Jwt,
        @Valid @RequestPart("metadata") metadata: VerificationSubmissionRequest,
        @RequestPart("files") files: List<MultipartFile>,
        request: HttpServletRequest,
    ) = service.submit(jwt.accountId(), MarketplaceSubjectType.CUSTOMER, verificationUploads(request, metadata, files)).toResponse(false)
}

@RestController
@RequestMapping("/api/v1/providers/me/verification")
@PreAuthorize("hasRole('SERVICE_PROVIDER')")
@SecurityRequirement(name = "bearerAuth")
@Tag(name = "Provider verification")
class ProviderVerificationController(private val service: VerificationTrustService) {
    @PutMapping("/documents", consumes = [MediaType.MULTIPART_FORM_DATA_VALUE])
    @Operation(summary = "Update provider CV and certificates after verification review", description =
        "Send one JSON metadata part and repeated files parts in matching order. Types: CV, CERTIFICATE, QUALIFICATION. " +
        "Each supplied type replaces all current attachments of that type. Other evidence and history are retained. " +
        "JPEG/PNG/PDF, up to 5 MiB per file and 10 current files. Verification status is preserved. " +
        "New attachments are provider-supplied documents. Returns 409 before initial review or during pending review.")
    fun updateDocuments(
        @AuthenticationPrincipal jwt: Jwt,
        @Valid @RequestPart("metadata") metadata: VerificationSubmissionRequest,
        @RequestPart("files") files: List<MultipartFile>,
        request: HttpServletRequest,
    ) = service.updateProviderDocuments(jwt.accountId(), verificationUploads(request, metadata, files)).toResponse(false)

    @GetMapping
    @Operation(summary = "Get the current provider's marketplace-verification state")
    fun get(@AuthenticationPrincipal jwt: Jwt) =
        service.getForCurrent(jwt.accountId(), MarketplaceSubjectType.PROVIDER).toResponse(false)

    @PostMapping("/submissions", consumes = [MediaType.MULTIPART_FORM_DATA_VALUE])
    @Operation(
        summary = "Submit provider verification evidence",
        description = KYC_MULTIPART + " Providers may include multiple CV, QUALIFICATION, CERTIFICATE, WORK_PHOTO, " +
            "PORTFOLIO, REFERENCE, or OTHER attachments (JPEG/PNG/PDF). Each file needs a unique identifier.",
        requestBody = io.swagger.v3.oas.annotations.parameters.RequestBody(
            required = true,
            content = [io.swagger.v3.oas.annotations.media.Content(mediaType = MediaType.MULTIPART_FORM_DATA_VALUE,
                encoding = [Encoding(name = "metadata", contentType = MediaType.APPLICATION_JSON_VALUE)])],
        ),
    )
    @ApiResponse(responseCode = "200", description = "OK")
    @ApiResponse(responseCode = "400", description = "Invalid verification evidence or multipart request",
        content = [Content(mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE, schema = Schema(implementation = ProblemDetail::class))])
    @ApiResponse(responseCode = "409", description = "Verification cannot be submitted in its current state",
        content = [Content(mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE, schema = Schema(implementation = ProblemDetail::class))])
    @ApiResponse(responseCode = "413", description = "Evidence file or multipart request exceeds its size limit",
        content = [Content(mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE, schema = Schema(implementation = ProblemDetail::class))])
    @ApiResponse(responseCode = "415", description = "Unsupported request, metadata, or evidence media type",
        content = [Content(mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE, schema = Schema(implementation = ProblemDetail::class))])
    fun submit(
        @AuthenticationPrincipal jwt: Jwt,
        @Valid @RequestPart("metadata") metadata: VerificationSubmissionRequest,
        @RequestPart("files") files: List<MultipartFile>,
        request: HttpServletRequest,
    ) = service.submit(jwt.accountId(), MarketplaceSubjectType.PROVIDER, verificationUploads(request, metadata, files)).toResponse(false)
}

@RestController
@RequestMapping("/api/v1/admin/verifications")
@PreAuthorize("hasRole('ADMIN')")
@SecurityRequirement(name = "bearerAuth")
@Tag(name = "Verification administration")
class AdminVerificationController(private val service: VerificationTrustService) {
    @GetMapping
    @Operation(summary = "List submitted verifications for administrative review")
    fun list(
        @AuthenticationPrincipal jwt: Jwt,
        @RequestParam(required = false) subjectType: MarketplaceSubjectType?,
        @RequestParam(required = false) status: MarketplaceVerificationStatus?,
        @RequestParam(defaultValue = "0") page: Int,
        @RequestParam(defaultValue = "20") size: Int,
    ) = service.listForAdmin(jwt.accountId(), subjectType, status, page, size).toResponse()

    @GetMapping("/{verificationId}")
    @Operation(summary = "Get a verification submission, private applicant details, provider portfolio, and decision history")
    fun get(@AuthenticationPrincipal jwt: Jwt, @PathVariable verificationId: UUID) =
        service.getForAdmin(jwt.accountId(), verificationId).toResponse(true)

    @PostMapping("/{verificationId}/decision")
    @Operation(summary = "Approve or reject the current pending attempt identified by submissionId")
    @ApiResponse(responseCode = "200", description = "Decision recorded for the specified attempt")
    @ApiResponse(responseCode = "400", description = "Invalid decision body or missing submissionId",
        content = [Content(mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE, schema = Schema(implementation = ProblemDetail::class))])
    @ApiResponse(responseCode = "409", description = "The specified attempt is no longer reviewable",
        content = [Content(mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE, schema = Schema(implementation = ProblemDetail::class))])
    fun decide(
        @AuthenticationPrincipal jwt: Jwt,
        @PathVariable verificationId: UUID,
        @Valid @RequestBody request: VerificationDecisionRequest,
    ) = service.decide(jwt.accountId(), verificationId, request.decision, request.reason, request.submissionId).toResponse(true)
}

@RestController
@RequestMapping("/api/v1/verifications/evidence")
@SecurityRequirement(name = "bearerAuth")
@Tag(name = "Protected verification evidence")
class VerificationEvidenceController(private val service: VerificationTrustService) {
    @GetMapping("/{evidenceId}/content")
    @Operation(summary = "Download evidence owned by the current user or accessible to an administrator")
    @ApiResponse(
        responseCode = "200", description = "Protected evidence attachment with the stored media type",
        headers = [
            Header(name = HttpHeaders.CACHE_CONTROL, description = "no-store", schema = Schema(type = "string")),
            Header(name = HttpHeaders.CONTENT_DISPOSITION, description = "Attachment filename", schema = Schema(type = "string")),
        ],
        content = [
            Content(mediaType = MediaType.IMAGE_JPEG_VALUE, schema = Schema(type = "string", format = "binary")),
            Content(mediaType = MediaType.IMAGE_PNG_VALUE, schema = Schema(type = "string", format = "binary")),
            Content(mediaType = MediaType.APPLICATION_PDF_VALUE, schema = Schema(type = "string", format = "binary")),
        ],
    )
    @ApiResponse(responseCode = "401", description = "Authentication required",
        content = [Content(mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE, schema = Schema(implementation = ProblemDetail::class))])
    @ApiResponse(responseCode = "403", description = "Evidence belongs to another user",
        content = [Content(mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE, schema = Schema(implementation = ProblemDetail::class))])
    @ApiResponse(responseCode = "404", description = "Evidence or protected object is missing",
        content = [Content(mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE, schema = Schema(implementation = ProblemDetail::class))])
    @ApiResponse(responseCode = "503", description = "Protected storage is unavailable",
        content = [Content(mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE, schema = Schema(implementation = ProblemDetail::class))])
    fun download(@AuthenticationPrincipal jwt: Jwt, @PathVariable evidenceId: UUID): ResponseEntity<ByteArray> {
        val download = service.downloadEvidence(jwt.accountId(), evidenceId)
        return ResponseEntity.ok()
            .cacheControl(CacheControl.noStore())
            .contentType(MediaType.parseMediaType(download.contentType))
            .header(
                HttpHeaders.CONTENT_DISPOSITION,
                ContentDisposition.attachment().filename(download.originalFilename, StandardCharsets.UTF_8).build().toString(),
            )
            .contentLength(download.content.size.toLong())
            .body(download.content)
    }
}
