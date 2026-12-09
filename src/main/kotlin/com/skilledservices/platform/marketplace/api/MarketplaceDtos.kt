package com.skilledservices.platform.marketplace.api

import com.fasterxml.jackson.annotation.JsonInclude

import com.skilledservices.platform.marketplace.application.CategoryCommand
import com.skilledservices.platform.marketplace.application.CategoryTree
import com.skilledservices.platform.marketplace.application.CategoryUpdateCommand
import com.skilledservices.platform.marketplace.application.SubcategoryCommand
import jakarta.validation.Valid
import com.skilledservices.platform.marketplace.application.PublicProvider
import com.skilledservices.platform.marketplace.application.ProviderRecommendation
import com.skilledservices.platform.marketplace.application.ProviderReliabilitySignals
import com.skilledservices.platform.marketplace.domain.ServiceCategory
import com.skilledservices.platform.profiles.api.DistrictResponse
import com.skilledservices.platform.profiles.api.toResponse
import com.skilledservices.platform.profiles.application.ProfilePhotoUrls
import com.skilledservices.platform.profiles.domain.ProviderQualification
import com.skilledservices.platform.profiles.domain.ProviderWorkSample
import io.swagger.v3.oas.annotations.media.Schema
import jakarta.validation.constraints.NotBlank
import jakarta.validation.constraints.Size
import java.math.BigDecimal
import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalTime
import java.util.UUID

data class LocalizedCategoryName(val en: String, val am: String)

data class CategoryResponse(
    val id: UUID,
    val parentId: UUID?,
    val name: LocalizedCategoryName,
    val description: String?,
    val active: Boolean,
    val createdAt: Instant,
    val updatedAt: Instant,
    val subcategories: List<CategoryResponse> = emptyList(),
    val descriptionAm: String? = null,
)

data class CreateCategoryRequest(
    val parentId: UUID? = null,
    @field:NotBlank @field:Size(min = 2, max = 120) val nameEn: String,
    @field:NotBlank @field:Size(min = 2, max = 120) val nameAm: String,
    @field:Size(max = 1000) val description: String? = null,
    @field:Size(max = 1000) val descriptionAm: String? = null,
    val active: Boolean = true,
    @field:Valid @field:Size(max = 50) val subcategories: List<CreateSubcategoryRequest> = emptyList(),
)

data class CreateSubcategoryRequest(
    @field:NotBlank @field:Size(min = 2, max = 120) val nameEn: String,
    @field:NotBlank @field:Size(min = 2, max = 120) val nameAm: String,
    @field:Size(max = 1000) val description: String? = null,
    @field:Size(max = 1000) val descriptionAm: String? = null,
    val active: Boolean = true,
)

data class UpdateCategoryRequest(
    @field:Size(min = 2, max = 120) val nameEn: String? = null,
    @field:Size(min = 2, max = 120) val nameAm: String? = null,
    @field:Size(max = 1000) val description: String? = null,
    @field:Size(max = 1000) val descriptionAm: String? = null,
    val active: Boolean? = null,
)

data class ProviderCategoriesRequest(
    @field:Size(min = 1, max = 20) val categoryIds: Set<UUID>,
)

data class PublicAvailabilityRangeResponse(
    val dayOfWeek: DayOfWeek,
    @field:Schema(type = "string", format = "time") val startTime: LocalTime,
    @field:Schema(type = "string", format = "time") val endTime: LocalTime,
)

data class PublicProviderResponse(
    val providerId: UUID,
    val fullName: String?,
    val professionalTitle: String?,
    val qualificationSummary: String?,
    val professionalDescription: String,
    val categories: List<CategoryResponse>,
    val skills: Set<String>,
    val experienceYears: Int,
    val serviceArea: String,
    @field:Schema(description = "Recognized Addis Ababa districts explicitly listed in the provider's service area")
    val districts: List<DistrictResponse>,
    val coversAllAddisAbaba: Boolean,
    val pricingSummary: String,
    val startingRateEtb: BigDecimal?,
    val portfolioSummary: String?,
    val profilePhotoAvailable: Boolean,
    val profilePhotoUrl: String?,
    val available: Boolean,
    val availability: List<PublicAvailabilityRangeResponse>,
    val verificationApproved: Boolean,
    val averageRating: Double?,
    val ratingCount: Long,
    val profileUpdatedAt: Instant,
    @field:Schema(description = "Provider-submitted qualifications included on the public profile detail")
    val qualifications: List<ProviderQualification>?,
    @field:Schema(description = "Provider-submitted portfolio entries included on the public profile detail")
    val previousWork: List<ProviderWorkSample>?,
    @field:Schema(description = "Weighted score out of 100 and point breakdown, returned only for recommendation search")
    val recommendation: ProviderRecommendation? = null,
    val reliability: ProviderReliabilitySignals,
    @get:JsonInclude(JsonInclude.Include.ALWAYS)
    @field:Schema(nullable = true, description = "MALE or FEMALE, or null until a gender is selected.")
    val gender: String?,
)

internal fun CreateCategoryRequest.toCommand() = CategoryCommand(parentId, nameEn, nameAm, description, active, descriptionAm,
    subcategories.map { SubcategoryCommand(it.nameEn, it.nameAm, it.description, it.active, it.descriptionAm) })
internal fun UpdateCategoryRequest.toCommand() = CategoryUpdateCommand(nameEn, nameAm, description, active, descriptionAm)
internal fun ServiceCategory.toResponse(subcategories: List<CategoryResponse> = emptyList()) = CategoryResponse(
    id, parentId, LocalizedCategoryName(nameEn, nameAm), description, active, createdAt, updatedAt, subcategories, descriptionAm,
)
internal fun CategoryTree.toResponse() = category.toResponse(subcategories.map { it.toResponse() })
internal fun PublicProvider.toResponse(includeDetails: Boolean = false) = PublicProviderResponse(
    providerId = profile.providerId,
    fullName = profile.fullName,
    professionalTitle = profile.professionalTitle,
    qualificationSummary = profile.qualificationSummary,
    professionalDescription = profile.professionalDescription,
    categories = categories.map { it.toResponse() },
    skills = profile.skills,
    experienceYears = profile.experienceYears,
    serviceArea = profile.serviceArea,
    districts = districts.map { it.toResponse() },
    coversAllAddisAbaba = coversAllAddisAbaba,
    pricingSummary = profile.pricingSummary,
    startingRateEtb = profile.startingRateEtb,
    portfolioSummary = profile.portfolioSummary,
    profilePhotoAvailable = profile.profilePhotoAvailable,
    profilePhotoUrl = profile.profilePhotoObjectId?.let { ProfilePhotoUrls.publicProvider(profile.providerId, it) },
    available = profile.available,
    availability = profile.availabilityRanges.map { PublicAvailabilityRangeResponse(it.dayOfWeek, it.startTime, it.endTime) },
    verificationApproved = verificationApproved,
    averageRating = averageRating,
    ratingCount = ratingCount,
    profileUpdatedAt = profile.profileUpdatedAt,
    qualifications = profile.qualifications.takeIf { includeDetails },
    previousWork = profile.previousWork.takeIf { includeDetails },
    recommendation = recommendation,
    reliability = reliability,
    gender = gender?.name,
)
