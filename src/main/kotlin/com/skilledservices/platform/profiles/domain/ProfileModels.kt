package com.skilledservices.platform.profiles.domain

import java.math.BigDecimal
import java.time.Instant
import java.time.LocalDate
import java.util.UUID

enum class Gender {
    MALE,
    FEMALE,
}

data class CustomerProfile(
    val accountId: UUID,
    val fullName: String,
    val serviceAreaId: String,
    val serviceAreaName: String,
    val preferredLanguage: String,
    val profilePhotoObjectId: UUID?,
    val setupComplete: Boolean,
    val createdAt: Instant,
    val updatedAt: Instant,
    val dateOfBirth: LocalDate?,
    val gender: Gender?,
)

data class ProviderProfile(
    val accountId: UUID,
    val fullName: String?,
    val professionalDescription: String,
    val skills: Set<String>,
    val experienceYears: Int,
    val serviceArea: String,
    val pricingSummary: String,
    val portfolioSummary: String?,
    val profilePhotoObjectId: UUID?,
    val setupComplete: Boolean,
    val createdAt: Instant,
    val updatedAt: Instant,
    val professionalTitle: String?,
    val qualificationSummary: String?,
    val startingRateEtb: BigDecimal?,
    val qualifications: List<ProviderQualification>,
    val previousWork: List<ProviderWorkSample>,
    val dateOfBirth: LocalDate?,
    val gender: Gender?,
)

data class ProviderQualification(
    val title: String,
    val issuer: String?,
    val awardedYear: Int?,
)

const val MAX_PROVIDER_WORK_SAMPLES = 20

data class ProviderWorkSample(
    val title: String,
    val description: String,
    val imageUrl: String?,
)

interface CustomerProfileStore {
    fun findByAccountId(accountId: UUID): CustomerProfile?
    fun save(profile: CustomerProfile): CustomerProfile
}

interface ProviderProfileStore {
    fun findByAccountId(accountId: UUID): ProviderProfile?
    fun findAll(): List<ProviderProfile>
    fun save(profile: ProviderProfile): ProviderProfile
}
