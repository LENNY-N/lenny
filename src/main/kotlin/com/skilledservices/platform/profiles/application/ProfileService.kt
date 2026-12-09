package com.skilledservices.platform.profiles.application

import com.skilledservices.platform.feedback.domain.CustomerRating
import com.skilledservices.platform.feedback.domain.CustomerRatingQuery
import com.skilledservices.platform.identity.application.AccountContactSnapshot
import com.skilledservices.platform.identity.application.IdentityContactService
import com.skilledservices.platform.identity.application.IdentityAccountQuery
import com.skilledservices.platform.identity.domain.AccountGender
import com.skilledservices.platform.identity.domain.AccountRole
import com.skilledservices.platform.identity.domain.AccountStore
import com.skilledservices.platform.profiles.domain.CustomerProfile
import com.skilledservices.platform.profiles.domain.CustomerProfileStore
import com.skilledservices.platform.profiles.domain.ProfileInvalidException
import com.skilledservices.platform.profiles.domain.ProfileNotFoundException
import com.skilledservices.platform.profiles.domain.ProfileRoleRequiredException
import com.skilledservices.platform.profiles.domain.ProviderProfile
import com.skilledservices.platform.profiles.domain.ProviderProfileStore
import com.skilledservices.platform.profiles.domain.ProviderQualification
import com.skilledservices.platform.profiles.domain.ProviderWorkSample
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.math.BigDecimal
import java.net.URI
import java.time.Clock
import java.time.LocalDate
import java.time.ZoneId
import java.util.UUID

data class CustomerProfileCommand(
    val fullName: String,
    val email: String?,
    val phone: String?,
    val preferredLanguage: String,
    val serviceAreaId: String?,
    val serviceAreaName: String? = null,
    val dateOfBirth: LocalDate? = null,
    val gender: AccountGender? = null,
)

data class CustomerProfileView(
    val profile: CustomerProfile,
    val contact: AccountContactSnapshot,
    val setupComplete: Boolean,
    val rating: CustomerRating,
    val district: AddisAbabaDistrict?,
)

data class ProviderProfileCommand(
    val fullName: String?,
    val email: String?,
    val phone: String?,
    val professionalDescription: String,
    val skills: Set<String>,
    val experienceYears: Int,
    val serviceArea: String,
    val pricingSummary: String,
    val portfolioSummary: String?,
    val professionalTitle: String?,
    val qualificationSummary: String?,
    val startingRateEtb: BigDecimal?,
    val qualifications: List<ProviderQualification>?,
    val previousWork: List<ProviderWorkSample>?,
    val dateOfBirth: LocalDate? = null,
    val gender: AccountGender? = null,
)

data class ProviderProfileView(
    val profile: ProviderProfile,
    val contact: AccountContactSnapshot,
    val setupComplete: Boolean,
) {
    val serviceArea: String
        get() = profile.serviceArea
}

@Service
class ProfileService(
    private val customerStore: CustomerProfileStore,
    private val providerStore: ProviderProfileStore,
    private val accounts: AccountStore,
    private val work: ProviderWorkService,
    private val identityAccountQuery: IdentityAccountQuery,
    private val identityContactService: IdentityContactService,
    private val districtCatalog: AddisAbabaDistrictCatalog,
    private val customerRatings: CustomerRatingQuery,
    private val clock: Clock,
) {
    @Transactional(readOnly = true)
    fun getCustomer(accountId: UUID): CustomerProfileView {
        requireRole(accountId, AccountRole.CUSTOMER)
        val profile = customerStore.findByAccountId(accountId) ?: throw ProfileNotFoundException()
        val contact = identityAccountQuery.accountContact(accountId) ?: throw ProfileRoleRequiredException()
        return profile.toView(contact)
    }

    @Transactional
    fun putCustomer(accountId: UUID, command: CustomerProfileCommand): CustomerProfileView {
        accounts.lockActiveProfileAccount(accountId)
        requireRole(accountId, AccountRole.CUSTOMER)
        val fullName = cleanRequired(command.fullName, "fullName", 2, 160)
        val language = cleanRequired(command.preferredLanguage, "preferredLanguage", 2, 32)
        val existing = customerStore.findByAccountId(accountId)
        val serviceAreaId = command.serviceAreaId?.let { cleanRequired(it, "serviceAreaId", 2, 100) }
        val namedDistrict = command.serviceAreaName?.let {
            val name = cleanRequired(it, "serviceAreaName", 2, 160)
            districtCatalog.findByName(name) ?: throw ProfileInvalidException("serviceAreaName must match an Addis Ababa district")
        }
        val districtById = serviceAreaId?.let(districtCatalog::findByIdOrLegacyId)
        val district = if (serviceAreaId == null) namedDistrict else districtById
        if (namedDistrict != null && district != namedDistrict) {
            throw ProfileInvalidException("serviceAreaId and serviceAreaName must identify the same district")
        }
        val retainsExistingLegacyArea = serviceAreaId != null && existing?.serviceAreaId == serviceAreaId
        if (district == null && !retainsExistingLegacyArea) {
            throw ProfileInvalidException("Supply an Addis Ababa district ID or name from GET /api/v1/districts")
        }
        saveDemographics(accountId, command.dateOfBirth, command.gender)
        val contact = identityContactService.updateCustomerContact(accountId, command.email, command.phone)
        val now = clock.instant()
        val setupComplete = contact.requiredContactVerified && contact.demographicsProvided
        val saved = customerStore.save(
            CustomerProfile(
                accountId = accountId,
                fullName = fullName,
                serviceAreaId = district?.id ?: requireNotNull(serviceAreaId),
                serviceAreaName = district?.name ?: requireNotNull(existing).serviceAreaName,
                preferredLanguage = language,
                profilePhotoObjectId = existing?.profilePhotoObjectId,
                setupComplete = setupComplete,
                createdAt = existing?.createdAt ?: now,
                updatedAt = now,
            ),
        )
        return saved.toView(contact)
    }

    @Transactional(readOnly = true)
    fun getProvider(accountId: UUID): ProviderProfileView {
        requireRole(accountId, AccountRole.SERVICE_PROVIDER)
        val profile = providerStore.findByAccountId(accountId) ?: throw ProfileNotFoundException()
        val contact = identityAccountQuery.accountContact(accountId) ?: throw ProfileRoleRequiredException()
        return profile.toView(contact)
    }

    @Transactional
    fun putProvider(accountId: UUID, command: ProviderProfileCommand): ProviderProfileView {
        accounts.lockActiveProfileAccount(accountId)
        requireRole(accountId, AccountRole.SERVICE_PROVIDER)
        val existing = providerStore.findByAccountId(accountId)
        val fullName = command.fullName?.let { cleanRequired(it, "fullName", 2, 160) } ?: existing?.fullName
        val description = cleanRequired(command.professionalDescription, "professionalDescription", 20, 4000)
        val area = cleanRequired(command.serviceArea, "serviceArea", 2, 160)
        val pricing = cleanRequired(command.pricingSummary, "pricingSummary", 2, 1000)
        if (command.experienceYears !in 0..80) throw ProfileInvalidException("experienceYears must be between 0 and 80")
        val skills = command.skills.map { cleanRequired(it, "skill", 2, 100) }.toSet()
        if (skills.isEmpty() || skills.size > 30) throw ProfileInvalidException("skills must contain between 1 and 30 unique values")
        val portfolio = command.portfolioSummary?.trim()?.takeIf { it.isNotEmpty() }
        if (portfolio != null && portfolio.length > 4000) throw ProfileInvalidException("portfolioSummary must not exceed 4000 characters")
        val qualifications = command.qualifications?.map {
            it.copy(
                title = cleanRequired(it.title, "qualification title", 2, 160),
                issuer = it.issuer?.let { issuer -> cleanRequired(issuer, "qualification issuer", 2, 160) },
            )
        } ?: existing?.qualifications.orEmpty()
        val existingWork = existing?.previousWork.orEmpty()
        val previousWork = command.previousWork?.map {
            cleanWorkSample(it).copy(imageUrl = it.imageUrl?.let { url -> cleanWorkImageUrl(url, existingWork) })
        } ?: existingWork

        saveDemographics(accountId, command.dateOfBirth, command.gender)
        val contact = identityContactService.updateProviderContact(accountId, command.email, command.phone)
        val now = clock.instant()
        val setupComplete = !fullName.isNullOrBlank() && contact.requiredContactVerified && contact.demographicsProvided
        val saved = providerStore.save(
            ProviderProfile(
                accountId = accountId,
                fullName = fullName,
                professionalDescription = description,
                skills = skills,
                experienceYears = command.experienceYears,
                serviceArea = area,
                pricingSummary = pricing,
                portfolioSummary = portfolio,
                profilePhotoObjectId = existing?.profilePhotoObjectId,
                setupComplete = setupComplete,
                createdAt = existing?.createdAt ?: now,
                updatedAt = now,
                professionalTitle = command.professionalTitle?.let { cleanRequired(it, "professionalTitle", 2, 160) }
                    ?: existing?.professionalTitle,
                qualificationSummary = command.qualificationSummary?.let { cleanRequired(it, "qualificationSummary", 2, 240) }
                    ?: existing?.qualificationSummary,
                startingRateEtb = command.startingRateEtb ?: existing?.startingRateEtb,
                qualifications = qualifications,
                previousWork = previousWork,
            ),
        )
        if (command.previousWork != null) work.removeUnusedPhotos(accountId, existingWork, previousWork)
        return saved.toView(contact)
    }

    private fun requireRole(accountId: UUID, role: AccountRole) {
        if (!identityAccountQuery.hasActiveRole(accountId, role)) throw ProfileRoleRequiredException()
    }

    private fun saveDemographics(accountId: UUID, dateOfBirth: LocalDate?, gender: AccountGender?) {
        if (dateOfBirth == null && gender == null) return
        val account = accounts.findByIdForUpdate(accountId) ?: throw ProfileRoleRequiredException()
        if (dateOfBirth != null && !dateOfBirth.isBefore(LocalDate.now(clock.withZone(ZoneId.of("Africa/Addis_Ababa"))))) {
            throw ProfileInvalidException("dateOfBirth must be in the past")
        }
        val birthDate = dateOfBirth ?: account.dateOfBirth
        val selectedGender = gender ?: account.gender
        if (account.dateOfBirth == birthDate && account.gender == selectedGender) return
        if (account.canSwitchMarketplaceMode && account.marketplaceMode == AccountRole.CUSTOMER &&
            ((account.dateOfBirth != null && birthDate != account.dateOfBirth) ||
                (account.gender != null && selectedGender != account.gender))
        ) throw ProfileInvalidException("Edit existing date of birth or gender in provider mode")
        accounts.save(account.copy(dateOfBirth = birthDate, gender = selectedGender, updatedAt = clock.instant()))
    }

    private fun cleanWorkImageUrl(value: String, existingWork: List<ProviderWorkSample>): String {
        val cleaned = cleanRequired(value, "work image URL", 1, 2048)
        if (cleaned.startsWith("/") && existingWork.any { it.imageUrl == cleaned }) return cleaned
        val uri = runCatching { URI(cleaned) }.getOrNull()
        if (uri?.scheme?.lowercase() != "https" || uri.host == null || uri.userInfo != null) {
            throw ProfileInvalidException("work image URL must be an HTTPS URL or an uploaded photo already on your profile")
        }
        val path = uri.rawPath
        if (path?.startsWith("/api/v1/providers/") == true && path.contains("/previous-work/") && path.endsWith("/photo")) {
            if (uri.rawQuery == null && uri.rawFragment == null && existingWork.any { it.imageUrl == path }) return path
            throw ProfileInvalidException("Use an uploaded photo already on your profile")
        }
        return cleaned
    }

    private fun cleanRequired(value: String, field: String, min: Int, max: Int): String {
        val cleaned = value.trim()
        if (cleaned.length !in min..max) throw ProfileInvalidException("$field must contain between $min and $max characters")
        return cleaned
    }

    private fun CustomerProfile.toView(contact: AccountContactSnapshot): CustomerProfileView =
        CustomerProfileView(this, contact, isCustomerSetupComplete(this, contact) ||
            (identityAccountQuery.canSwitchMarketplaceMode(accountId) &&
                isProviderSetupComplete(providerStore.findByAccountId(accountId), contact)), customerRatings.ratingForCustomer(accountId),
            districtCatalog.findByIdOrLegacyId(serviceAreaId))

    private fun ProviderProfile.toView(contact: AccountContactSnapshot): ProviderProfileView =
        ProviderProfileView(this, contact, isProviderSetupComplete(this, contact))

}

internal fun isCustomerSetupComplete(profile: CustomerProfile?, contact: AccountContactSnapshot): Boolean =
    profile != null &&
        profile.fullName.isNotBlank() &&
        profile.serviceAreaId.isNotBlank() &&
        profile.preferredLanguage.isNotBlank() &&
        contact.requiredContactVerified && contact.demographicsProvided

internal fun isProviderSetupComplete(profile: ProviderProfile?, contact: AccountContactSnapshot): Boolean =
    profile != null &&
        !profile.fullName.isNullOrBlank() &&
        profile.professionalDescription.isNotBlank() &&
        profile.skills.isNotEmpty() &&
        profile.serviceArea.isNotBlank() &&
        profile.pricingSummary.isNotBlank() &&
        contact.requiredContactVerified && contact.demographicsProvided
