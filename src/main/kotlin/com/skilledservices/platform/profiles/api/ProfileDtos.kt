package com.skilledservices.platform.profiles.api

import com.fasterxml.jackson.annotation.JsonInclude
import com.skilledservices.platform.profiles.application.AvailabilityRangeCommand
import com.skilledservices.platform.profiles.application.AddisAbabaDistrict
import com.skilledservices.platform.profiles.application.CustomerProfileCommand
import com.skilledservices.platform.profiles.application.CustomerProfileView
import com.skilledservices.platform.profiles.application.CustomerOnboardingStatus
import com.skilledservices.platform.profiles.application.ProviderAvailabilityCommand
import com.skilledservices.platform.profiles.application.ProviderProfileCommand
import com.skilledservices.platform.profiles.application.ProviderProfileView
import com.skilledservices.platform.profiles.application.ProviderOnboardingStatus
import com.skilledservices.platform.profiles.application.ProfilePhotoUrls
import com.skilledservices.platform.profiles.domain.Gender
import com.skilledservices.platform.profiles.domain.ProviderAvailability
import com.skilledservices.platform.profiles.domain.ProviderQualification
import com.skilledservices.platform.profiles.domain.MAX_PROVIDER_WORK_SAMPLES
import com.skilledservices.platform.profiles.domain.ProviderWorkSample
import io.swagger.v3.oas.annotations.media.Schema
import jakarta.validation.Valid
import jakarta.validation.constraints.Max
import jakarta.validation.constraints.Min
import jakarta.validation.constraints.NotBlank
import jakarta.validation.constraints.NotEmpty
import jakarta.validation.constraints.NotNull
import jakarta.validation.constraints.Email
import jakarta.validation.constraints.Pattern
import jakarta.validation.constraints.Size
import jakarta.validation.constraints.DecimalMin
import jakarta.validation.constraints.Digits
import java.math.BigDecimal
import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.util.UUID

data class CustomerProfileRequest(
    @field:NotBlank @field:Size(min = 2, max = 160)
    @field:Schema(example = "Sara Tadesse")
    val fullName: String,
    @field:Email @field:Size(max = 320)
    @field:Schema(example = "sara@example.com", nullable = true, description = "Must match the authenticated account email; null for phone-only accounts")
    val email: String? = null,
    @field:Pattern(regexp = "^\\+[1-9][0-9]{7,14}$", message = "must use E.164 format, for example +251911234567")
    @field:Schema(example = "+251911234567", nullable = true, requiredMode = Schema.RequiredMode.REQUIRED)
    val phone: String?,
    @field:NotBlank @field:Size(min = 2, max = 32)
    @field:Schema(example = "en")
    val preferredLanguage: String,
    @field:Size(min = 2, max = 100)
    @field:Pattern(regexp = "^[a-z0-9]+(?:-[a-z0-9]+)*$", message = "must be a lowercase service-area identifier")
    @field:Schema(example = "bole", description = "District ID. Supply this or serviceAreaName.")
    val serviceAreaId: String? = null,
    @field:Size(min = 2, max = 160)
    @field:Schema(example = "ቦሌ", description = "District name in English or Amharic. Supply this or serviceAreaId.")
    val serviceAreaName: String? = null,
    @field:NotNull
    @field:Schema(type = "string", format = "date", example = "1995-05-15", requiredMode = Schema.RequiredMode.REQUIRED)
    val dateOfBirth: LocalDate? = null,
    @field:NotNull
    @field:Schema(example = "FEMALE", requiredMode = Schema.RequiredMode.REQUIRED)
    val gender: Gender? = null,
)

data class DistrictResponse(
    val id: String,
    val name: String,
    val city: String = "Addis Ababa",
    val nameAm: String,
    val cityAm: String = "አዲስ አበባ",
)

data class CustomerProfileResponse(
    val accountId: UUID,
    val fullName: String,
    @get:JsonInclude(JsonInclude.Include.ALWAYS)
    val averageRating: Double?,
    val reviewCount: Long,
    @get:JsonInclude(JsonInclude.Include.ALWAYS)
    val email: String?,
    val emailVerified: Boolean,
    @get:JsonInclude(JsonInclude.Include.ALWAYS)
    @field:Schema(nullable = true, requiredMode = Schema.RequiredMode.REQUIRED)
    val phone: String?,
    val phoneVerified: Boolean,
    val serviceAreaId: String,
    val serviceAreaName: String,
    val serviceAreaNameAm: String?,
    val preferredLanguage: String,
    @get:JsonInclude(JsonInclude.Include.ALWAYS)
    @field:Schema(nullable = true, requiredMode = Schema.RequiredMode.REQUIRED)
    val profilePhotoUrl: String?,
    @get:JsonInclude(JsonInclude.Include.ALWAYS)
    @field:Schema(type = "string", format = "date", nullable = true)
    val dateOfBirth: LocalDate?,
    @get:JsonInclude(JsonInclude.Include.ALWAYS)
    @field:Schema(nullable = true)
    val gender: Gender?,
    val setupComplete: Boolean,
    val createdAt: Instant,
    val updatedAt: Instant,
)

data class ProviderQualificationRequest(
    @field:NotBlank @field:Size(max = 160) val title: String,
    @field:Size(max = 160) val issuer: String? = null,
    @field:Min(1900) @field:Max(9999) val awardedYear: Int? = null,
)

data class ProviderWorkSampleRequest(
    @field:NotBlank @field:Size(max = 160) val title: String,
    @field:NotBlank @field:Size(max = 2000) val description: String,
    @field:Size(max = 2048) val imageUrl: String? = null,
)

data class ProviderProfileRequest(
    @field:Size(min = 2, max = 160)
    @field:Schema(example = "Sara Tadesse", description = "Optional for backward compatibility; required to complete onboarding")
    val fullName: String? = null,
    @field:Email @field:Size(max = 320)
    @field:Schema(example = "provider@example.com", description = "Changing it clears email verification")
    val email: String? = null,
    @field:Pattern(regexp = "^\\+[1-9][0-9]{7,14}$", message = "must use E.164 format, for example +251911234567")
    @field:Schema(example = "+251911234567", description = "Changing it clears phone verification")
    val phone: String? = null,
    @field:NotBlank @field:Size(min = 20, max = 4000)
    val professionalDescription: String,
    @field:NotEmpty @field:Size(max = 30)
    val skills: Set<@NotBlank @Size(min = 2, max = 100) String>,
    @field:Min(0) @field:Max(80)
    val experienceYears: Int,
    @field:NotBlank @field:Size(min = 2, max = 160)
    val serviceArea: String,
    @field:NotBlank @field:Size(min = 2, max = 1000)
    val pricingSummary: String,
    @field:Size(max = 4000)
    val portfolioSummary: String? = null,
    @field:Size(min = 2, max = 160)
    val professionalTitle: String? = null,
    @field:Size(min = 2, max = 240)
    val qualificationSummary: String? = null,
    @field:DecimalMin("0.00") @field:Digits(integer = 10, fraction = 2)
    val startingRateEtb: BigDecimal? = null,
    @field:Valid @field:Size(max = 20)
    val qualifications: List<@jakarta.validation.constraints.NotNull ProviderQualificationRequest>? = null,
    @field:Valid @field:Size(max = MAX_PROVIDER_WORK_SAMPLES)
    val previousWork: List<@jakarta.validation.constraints.NotNull ProviderWorkSampleRequest>? = null,
    @field:NotNull
    @field:Schema(type = "string", format = "date", example = "1992-03-10", requiredMode = Schema.RequiredMode.REQUIRED)
    val dateOfBirth: LocalDate? = null,
    @field:NotNull
    @field:Schema(example = "MALE", requiredMode = Schema.RequiredMode.REQUIRED)
    val gender: Gender? = null,
)

data class ProviderProfileResponse(
    val accountId: UUID,
    @get:JsonInclude(JsonInclude.Include.ALWAYS)
    val fullName: String?,
    @get:JsonInclude(JsonInclude.Include.ALWAYS)
    val email: String?,
    val emailVerified: Boolean,
    @get:JsonInclude(JsonInclude.Include.ALWAYS)
    val phone: String?,
    val phoneVerified: Boolean,
    val professionalDescription: String,
    val skills: Set<String>,
    val experienceYears: Int,
    val serviceArea: String,
    val pricingSummary: String,
    val portfolioSummary: String?,
    val professionalTitle: String?,
    val qualificationSummary: String?,
    val startingRateEtb: BigDecimal?,
    val qualifications: List<ProviderQualification>,
    val previousWork: List<ProviderWorkSample>,
    val profilePhotoAvailable: Boolean,
    @get:JsonInclude(JsonInclude.Include.ALWAYS)
    @field:Schema(nullable = true, requiredMode = Schema.RequiredMode.REQUIRED)
    val profilePhotoUrl: String?,
    @get:JsonInclude(JsonInclude.Include.ALWAYS)
    @field:Schema(type = "string", format = "date", nullable = true)
    val dateOfBirth: LocalDate?,
    @get:JsonInclude(JsonInclude.Include.ALWAYS)
    @field:Schema(nullable = true)
    val gender: Gender?,
    val setupComplete: Boolean,
    val createdAt: Instant,
    val updatedAt: Instant,
)

data class AvailabilityRangeRequest(
    val dayOfWeek: DayOfWeek,
    @field:Schema(type = "string", format = "time", example = "08:30:00")
    val startTime: LocalTime,
    @field:Schema(type = "string", format = "time", example = "17:00:00")
    val endTime: LocalTime,
)

data class ProviderAvailabilityRequest(
    val available: Boolean,
    @field:Size(max = 100)
    val ranges: List<@Valid AvailabilityRangeRequest> = emptyList(),
)

data class AvailabilityRangeResponse(
    val id: UUID,
    val dayOfWeek: DayOfWeek,
    val startTime: LocalTime,
    val endTime: LocalTime,
)

data class ProviderAvailabilityResponse(
    val available: Boolean,
    val ranges: List<AvailabilityRangeResponse>,
    val updatedAt: Instant?,
)

data class ProviderSetupRequirementsResponse(
    val fullNameProvided: Boolean,
    val dateOfBirthProvided: Boolean,
    val genderSelected: Boolean,
    val professionalProfileProvided: Boolean,
    val requiredContactVerified: Boolean,
)

data class ProviderOnboardingStatusResponse(
    val accountStatus: String,
    val role: String,
    val setupStatus: String,
    val setupComplete: Boolean,
    val verificationStatus: String,
    val verificationSubmittedAt: Instant?,
    val marketplaceEligible: Boolean,
    val contactVerification: ContactVerificationStatusResponse,
    val requirements: ProviderSetupRequirementsResponse,
)

data class ContactVerificationStatusResponse(
    val emailVerified: Boolean,
    val phoneVerified: Boolean,
)

data class CustomerSetupRequirementsResponse(
    val fullNameProvided: Boolean,
    val dateOfBirthProvided: Boolean,
    val genderSelected: Boolean,
    val serviceAreaSelected: Boolean,
    val preferredLanguageSelected: Boolean,
    val requiredContactVerified: Boolean,
)

data class CustomerOnboardingStatusResponse(
    val role: String,
    val accountStatus: String,
    val setupStatus: String,
    val setupComplete: Boolean,
    val marketplaceEligible: Boolean,
    val contactVerification: ContactVerificationStatusResponse,
    val requirements: CustomerSetupRequirementsResponse,
    val verificationStatus: String,
    @get:JsonInclude(JsonInclude.Include.ALWAYS)
    @field:Schema(nullable = true, requiredMode = Schema.RequiredMode.REQUIRED)
    val verificationSubmittedAt: Instant?,
)

internal fun CustomerProfileRequest.toCommand() =
    CustomerProfileCommand(fullName, email, phone, preferredLanguage, serviceAreaId, serviceAreaName, dateOfBirth, gender)
internal fun AddisAbabaDistrict.toResponse() = DistrictResponse(id, name, nameAm = nameAm)
internal fun ProviderProfileRequest.toCommand() = ProviderProfileCommand(
    fullName, email, phone, professionalDescription, skills, experienceYears, serviceArea, pricingSummary, portfolioSummary,
    professionalTitle, qualificationSummary, startingRateEtb,
    qualifications?.map { ProviderQualification(it.title, it.issuer, it.awardedYear) },
    previousWork?.map { ProviderWorkSample(it.title, it.description, it.imageUrl) },
    dateOfBirth,
    gender,
)
internal fun ProviderAvailabilityRequest.toCommand() = ProviderAvailabilityCommand(
    available, ranges.map { AvailabilityRangeCommand(it.dayOfWeek, it.startTime, it.endTime) },
)
internal fun CustomerProfileView.toResponse() = CustomerProfileResponse(
    accountId = profile.accountId,
    fullName = profile.fullName,
    averageRating = rating.averageRating,
    reviewCount = rating.reviewCount,
    email = contact.email,
    emailVerified = contact.emailVerified,
    phone = contact.phone,
    phoneVerified = contact.phoneVerified,
    serviceAreaId = profile.serviceAreaId,
    serviceAreaName = profile.serviceAreaName,
    serviceAreaNameAm = district?.nameAm,
    preferredLanguage = profile.preferredLanguage,
    profilePhotoUrl = profile.profilePhotoObjectId?.let(ProfilePhotoUrls::own),
    dateOfBirth = profile.dateOfBirth,
    gender = profile.gender,
    setupComplete = setupComplete,
    createdAt = profile.createdAt,
    updatedAt = profile.updatedAt,
)
internal fun ProviderProfileView.toResponse() = ProviderProfileResponse(
    accountId = profile.accountId,
    fullName = profile.fullName,
    email = contact.email,
    emailVerified = contact.emailVerified,
    phone = contact.phone,
    phoneVerified = contact.phoneVerified,
    professionalDescription = profile.professionalDescription,
    skills = profile.skills,
    experienceYears = profile.experienceYears,
    serviceArea = profile.serviceArea,
    pricingSummary = profile.pricingSummary,
    portfolioSummary = profile.portfolioSummary,
    professionalTitle = profile.professionalTitle,
    qualificationSummary = profile.qualificationSummary,
    startingRateEtb = profile.startingRateEtb,
    qualifications = profile.qualifications,
    previousWork = profile.previousWork,
    profilePhotoAvailable = profile.profilePhotoObjectId != null,
    profilePhotoUrl = profile.profilePhotoObjectId?.let(ProfilePhotoUrls::own),
    dateOfBirth = profile.dateOfBirth,
    gender = profile.gender,
    setupComplete = setupComplete,
    createdAt = profile.createdAt,
    updatedAt = profile.updatedAt,
)
internal fun ProviderAvailability?.toResponse() = ProviderAvailabilityResponse(
    available = this?.available ?: false,
    ranges = this?.ranges?.map { AvailabilityRangeResponse(it.id, it.dayOfWeek, it.startTime, it.endTime) } ?: emptyList(),
    updatedAt = this?.updatedAt,
)
internal fun CustomerOnboardingStatus.toResponse() = CustomerOnboardingStatusResponse(
    role = role.name,
    accountStatus = accountStatus.name,
    setupStatus = setupStatus.name,
    setupComplete = setupComplete,
    marketplaceEligible = marketplaceEligible,
    contactVerification = ContactVerificationStatusResponse(
        emailVerified = contactVerification.emailVerified,
        phoneVerified = contactVerification.phoneVerified,
    ),
    requirements = CustomerSetupRequirementsResponse(
        fullNameProvided = requirements.fullNameProvided,
        dateOfBirthProvided = requirements.dateOfBirthProvided,
        genderSelected = requirements.genderSelected,
        serviceAreaSelected = requirements.serviceAreaSelected,
        preferredLanguageSelected = requirements.preferredLanguageSelected,
        requiredContactVerified = requirements.requiredContactVerified,
    ),
    verificationStatus = verificationStatus.name,
    verificationSubmittedAt = verificationSubmittedAt,
)
internal fun ProviderOnboardingStatus.toResponse() = ProviderOnboardingStatusResponse(
    accountStatus = accountStatus.name,
    role = role.name,
    setupStatus = setupStatus.name,
    setupComplete = setupComplete,
    verificationStatus = verificationStatus.name,
    verificationSubmittedAt = verificationSubmittedAt,
    marketplaceEligible = marketplaceEligible,
    contactVerification = ContactVerificationStatusResponse(contactVerification.emailVerified, contactVerification.phoneVerified),
    requirements = ProviderSetupRequirementsResponse(
        requirements.fullNameProvided,
        requirements.dateOfBirthProvided,
        requirements.genderSelected,
        requirements.professionalProfileProvided,
        requirements.requiredContactVerified,
    ),
)
