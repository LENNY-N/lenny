package com.skilledservices.platform.profiles.application

import com.skilledservices.platform.profiles.domain.AvailabilityRange
import com.skilledservices.platform.profiles.domain.Gender
import com.skilledservices.platform.profiles.domain.ProviderAvailabilityStore
import com.skilledservices.platform.profiles.domain.ProviderProfileStore
import com.skilledservices.platform.profiles.domain.ProviderQualification
import com.skilledservices.platform.profiles.domain.ProviderWorkSample
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.math.BigDecimal
import java.time.Instant
import java.util.UUID

data class DiscoverableProviderProfile(
    val providerId: UUID,
    val fullName: String?,
    val professionalTitle: String?,
    val qualificationSummary: String?,
    val professionalDescription: String,
    val skills: Set<String>,
    val experienceYears: Int,
    val serviceArea: String,
    val pricingSummary: String,
    val startingRateEtb: BigDecimal?,
    val portfolioSummary: String?,
    val profilePhotoObjectId: UUID?,
    val profileUpdatedAt: Instant,
    val available: Boolean,
    val availabilityRanges: List<AvailabilityRange>,
    val qualifications: List<ProviderQualification>,
    val previousWork: List<ProviderWorkSample>,
    val gender: Gender?,
) {
    val profilePhotoAvailable: Boolean
        get() = profilePhotoObjectId != null
}

interface ProviderDiscoveryProfileQuery {
    fun findAll(): List<DiscoverableProviderProfile>
    fun findByProviderId(providerId: UUID): DiscoverableProviderProfile?
}

@Service
class ProfileBackedProviderDiscoveryQuery(
    private val profiles: ProviderProfileStore,
    private val availability: ProviderAvailabilityStore,
) : ProviderDiscoveryProfileQuery {
    @Transactional(readOnly = true)
    override fun findAll(): List<DiscoverableProviderProfile> {
        val all = profiles.findAll()
        val schedules = availability.findByProviderIds(all.map { it.accountId }.toSet())
        return all.map { toPublicSource(it, schedules[it.accountId]) }
    }

    @Transactional(readOnly = true)
    override fun findByProviderId(providerId: UUID) = profiles.findByAccountId(providerId)?.let { toPublicSource(it, availability.findByProviderId(providerId)) }

    private fun toPublicSource(profile: com.skilledservices.platform.profiles.domain.ProviderProfile,
        schedule: com.skilledservices.platform.profiles.domain.ProviderAvailability?): DiscoverableProviderProfile {
        return DiscoverableProviderProfile(
            providerId = profile.accountId,
            fullName = profile.fullName,
            professionalTitle = profile.professionalTitle,
            qualificationSummary = profile.qualificationSummary,
            professionalDescription = profile.professionalDescription,
            skills = profile.skills,
            experienceYears = profile.experienceYears,
            serviceArea = profile.serviceArea,
            pricingSummary = profile.pricingSummary,
            startingRateEtb = profile.startingRateEtb,
            portfolioSummary = profile.portfolioSummary,
            profilePhotoObjectId = profile.profilePhotoObjectId,
            profileUpdatedAt = profile.updatedAt,
            available = schedule?.available == true,
            availabilityRanges = schedule?.ranges.orEmpty(),
            qualifications = profile.qualifications,
            previousWork = profile.previousWork,
            gender = profile.gender,
        )
    }
}
