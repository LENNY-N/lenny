package com.skilledservices.platform.profiles.api

import com.fasterxml.jackson.annotation.JsonInclude
import com.skilledservices.platform.identity.domain.AccountGender
import com.skilledservices.platform.profiles.application.EvidenceUpload
import com.skilledservices.platform.profiles.application.VerificationDetailsResult
import com.skilledservices.platform.profiles.domain.ProviderQualification
import com.skilledservices.platform.profiles.domain.ProviderWorkSample
import com.skilledservices.platform.profiles.domain.InvalidVerificationEvidenceException
import com.skilledservices.platform.profiles.domain.MAX_VERIFICATION_EVIDENCE_BYTES
import com.skilledservices.platform.profiles.domain.MAX_VERIFICATION_EVIDENCE_FILES
import com.skilledservices.platform.profiles.domain.MarketplaceVerification
import com.skilledservices.platform.profiles.domain.MarketplaceVerificationStatus
import com.skilledservices.platform.profiles.domain.UploadTooLargeException
import com.skilledservices.platform.profiles.domain.VERIFICATION_IDENTIFIER_PATTERN
import com.skilledservices.platform.profiles.domain.VerificationDecisionValue
import com.skilledservices.platform.shared.api.PageResponse
import io.swagger.v3.oas.annotations.media.Schema
import jakarta.servlet.http.HttpServletRequest
import jakarta.validation.Valid
import jakarta.validation.constraints.NotBlank
import jakarta.validation.constraints.Size
import org.springframework.http.MediaType
import org.springframework.web.multipart.MultipartFile
import java.time.Instant
import java.time.LocalDate
import java.util.UUID

data class EvidenceDescriptorRequest(
    @field:NotBlank @field:Size(min = 1, max = 100)
    @field:Schema(example = "identity-front", minLength = 1, maxLength = 100, pattern = VERIFICATION_IDENTIFIER_PATTERN)
    val identifier: String,
    @field:NotBlank @field:Size(min = 2, max = 100)
    @field:Schema(example = "Government ID", description = "Exact document type, SELFIE, or provider supporting evidence type")
    val type: String,
)

data class VerificationSubmissionRequest(
    @field:Size(min = 1, max = MAX_VERIFICATION_EVIDENCE_FILES)
    val evidence: List<@Valid EvidenceDescriptorRequest>,
)

data class VerificationDecisionRequest(
    val decision: VerificationDecisionValue,
    @field:NotBlank @field:Size(min = 3, max = 2000)
    val reason: String,
    @field:Schema(description = "ID of the current submission whose evidence the administrator reviewed")
    val submissionId: UUID,
)

data class VerificationEvidenceResponse(
    val id: UUID,
    val identifier: String,
    val type: String,
    val originalFilename: String,
    val contentType: String,
    val sizeBytes: Long,
    val uploadedAt: Instant,
    val downloadPath: String,
)

data class VerificationSubmissionResponse(
    val id: UUID,
    val submittedAt: Instant,
    val evidence: List<VerificationEvidenceResponse>,
)

data class VerificationDecisionResponse(
    val resultingStatus: String,
    val reason: String,
    val decidedAt: Instant,
    val reviewerAdminId: UUID?,
)

data class VerificationApplicantResponse(
    val fullName: String?,
    val dateOfBirth: LocalDate?,
    val gender: AccountGender?,
    val email: String?,
    val emailVerified: Boolean,
    val phone: String?,
    val phoneVerified: Boolean,
    val serviceArea: String?,
    val providerProfile: VerificationProviderProfileResponse?,
)

data class VerificationProviderProfileResponse(
    val professionalTitle: String?,
    val professionalDescription: String,
    val skills: Set<String>,
    val experienceYears: Int,
    val qualificationSummary: String?,
    val qualifications: List<ProviderQualification>,
    val portfolioSummary: String?,
    val previousWork: List<ProviderWorkSample>,
)

data class VerificationResponse(
    val id: UUID,
    val subjectUserId: UUID,
    val subjectType: String,
    val status: String,
    val submittedAt: Instant?,
    val reviewedAt: Instant?,
    val decisionReason: String?,
    @get:JsonInclude(JsonInclude.Include.ALWAYS)
    @field:Schema(types = ["string", "null"], requiredMode = Schema.RequiredMode.REQUIRED,
        description = "Current rejection reason, or null for other statuses")
    val rejectionReason: String?,
    @get:JsonInclude(JsonInclude.Include.ALWAYS)
    @field:Schema(types = ["string", "null"], format = "uuid", requiredMode = Schema.RequiredMode.REQUIRED,
        description = "Authoritative current submission ID, or null if no attempt can be identified")
    val currentSubmissionId: UUID?,
    val reviewerAdminId: UUID?,
    val submissions: List<VerificationSubmissionResponse>,
    val decisions: List<VerificationDecisionResponse>,
    val createdAt: Instant,
    val updatedAt: Instant,
    @get:JsonInclude(JsonInclude.Include.NON_NULL)
    @field:Schema(description = "Private applicant and provider portfolio details returned to administrators only")
    val applicant: VerificationApplicantResponse?,
)

data class VerificationSummaryResponse(
    val id: UUID,
    val subjectUserId: UUID,
    val subjectType: String,
    val status: String,
    val submittedAt: Instant?,
    val updatedAt: Instant,
)

internal fun verificationUploads(
    request: HttpServletRequest,
    metadata: VerificationSubmissionRequest,
    files: List<MultipartFile>,
): List<EvidenceUpload> {
    val parts = request.parts
    val metadataType = parts.singleOrNull { it.name == "metadata" }?.contentType
    if (metadataType == null || !MediaType.APPLICATION_JSON.includes(MediaType.parseMediaType(metadataType)) ||
        parts.size != files.size + 1 || parts.any { it.name != "metadata" && (it.name != "files" || it.submittedFileName == null) }
    ) {
        throw InvalidVerificationEvidenceException("Send exactly one JSON metadata part and only files as binary parts")
    }
    if (metadata.evidence.size != files.size) {
        throw InvalidVerificationEvidenceException(
            "Each evidence descriptor must have one file in the same list position",
        )
    }
    if (files.any { it.size > MAX_VERIFICATION_EVIDENCE_BYTES }) {
        throw UploadTooLargeException(MAX_VERIFICATION_EVIDENCE_BYTES)
    }
    return metadata.evidence.zip(files).map { (descriptor, file) ->
        EvidenceUpload(
            identifier = descriptor.identifier,
            type = descriptor.type,
            originalFilename = file.originalFilename ?: "evidence",
            contentType = file.contentType ?: "application/octet-stream",
            sizeBytes = file.size,
            openContent = { file.inputStream },
        )
    }
}

internal fun VerificationDetailsResult.toResponse(adminView: Boolean) = VerificationResponse(
    id = verification.id,
    subjectUserId = verification.accountId,
    subjectType = verification.subjectType.name,
    status = verification.status.name,
    submittedAt = verification.submittedAt,
    reviewedAt = verification.reviewedAt,
    decisionReason = verification.decisionNote,
    currentSubmissionId = verification.currentSubmissionId,
    rejectionReason = verification.decisionNote.takeIf { verification.status == MarketplaceVerificationStatus.REJECTED },
    reviewerAdminId = verification.reviewerAdminId.takeIf { adminView },
    submissions = submissions.map { item ->
        VerificationSubmissionResponse(
            id = item.submission.id,
            submittedAt = item.submission.submittedAt,
            evidence = item.evidence.map {
                VerificationEvidenceResponse(
                    it.id, it.identifier, it.type, it.originalFilename, it.contentType, it.sizeBytes, it.uploadedAt,
                    "/api/v1/verifications/evidence/${it.id}/content",
                )
            },
        )
    },
    decisions = decisions.map {
        VerificationDecisionResponse(it.resultingStatus.name, it.reason, it.decidedAt, it.reviewerAdminId.takeIf { adminView })
    },
    createdAt = verification.createdAt,
    updatedAt = verification.updatedAt,
    applicant = applicant?.takeIf { adminView }?.let { person ->
        VerificationApplicantResponse(
            person.fullName, person.contact.dateOfBirth, person.contact.gender, person.contact.email,
            person.contact.emailVerified, person.contact.phone, person.contact.phoneVerified, person.serviceArea,
            person.provider?.let {
                VerificationProviderProfileResponse(
                    it.professionalTitle, it.professionalDescription, it.skills, it.experienceYears,
                    it.qualificationSummary, it.qualifications, it.portfolioSummary, it.previousWork,
                )
            },
        )
    },
)

internal fun MarketplaceVerification.toSummary() = VerificationSummaryResponse(
    id, accountId, subjectType.name, status.name, submittedAt, updatedAt,
)

internal fun com.skilledservices.platform.profiles.domain.VerificationPage.toResponse() = PageResponse(
    items = items.map { it.toSummary() },
    page = page,
    size = size,
    totalItems = totalItems,
    totalPages = totalPages,
    hasNext = page + 1 < totalPages,
)
