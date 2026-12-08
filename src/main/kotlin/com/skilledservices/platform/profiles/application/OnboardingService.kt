package com.skilledservices.platform.profiles.application

import com.skilledservices.platform.identity.application.IdentityAccountQuery
import com.skilledservices.platform.identity.domain.AccountRole
import com.skilledservices.platform.identity.domain.AccountStatus
import com.skilledservices.platform.profiles.domain.CustomerProfileStore
import com.skilledservices.platform.profiles.domain.MarketplaceSubjectType
import com.skilledservices.platform.profiles.domain.MarketplaceVerificationStatus
import com.skilledservices.platform.profiles.domain.MarketplaceVerificationStore
import com.skilledservices.platform.profiles.domain.ProfileRoleRequiredException
import com.skilledservices.platform.profiles.domain.ProviderProfileStore
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.time.Instant
import java.util.UUID

enum class SetupStatus { NOT_STARTED, IN_PROGRESS, COMPLETE }

data class ContactVerificationStatus(
    val emailVerified: Boolean,
    val phoneVerified: Boolean,
)

data class CustomerSetupRequirements(
    val fullNameProvided: Boolean,
    val dateOfBirthProvided: Boolean,
    val genderSelected: Boolean,
    val serviceAreaSelected: Boolean,
    val preferredLanguageSelected: Boolean,
    val requiredContactVerified: Boolean,
) {
    val complete: Boolean
        get() = fullNameProvided && dateOfBirthProvided && genderSelected && serviceAreaSelected && preferredLanguageSelected && requiredContactVerified
}

data class CustomerOnboardingStatus(
    val accountStatus: AccountStatus,
    val role: AccountRole,
    val setupStatus: SetupStatus,
    val setupComplete: Boolean,
    val marketplaceEligible: Boolean,
    val contactVerification: ContactVerificationStatus,
    val requirements: CustomerSetupRequirements,
    val verificationStatus: MarketplaceVerificationStatus,
    val verificationSubmittedAt: Instant?,
)

data class ProviderSetupRequirements(
    val fullNameProvided: Boolean,
    val dateOfBirthProvided: Boolean,
    val genderSelected: Boolean,
    val professionalProfileProvided: Boolean,
    val requiredContactVerified: Boolean,
) {
    val complete: Boolean
        get() = fullNameProvided && dateOfBirthProvided && genderSelected && professionalProfileProvided && requiredContactVerified
}

data class ProviderOnboardingStatus(
    val accountStatus: AccountStatus,
    val role: AccountRole,
    val setupStatus: SetupStatus,
    val setupComplete: Boolean,
    val marketplaceEligible: Boolean,
    val contactVerification: ContactVerificationStatus,
    val requirements: ProviderSetupRequirements,
    val verificationStatus: MarketplaceVerificationStatus,
    val verificationSubmittedAt: Instant?,
)

@Service
class OnboardingService(
    private val identityAccountQuery: IdentityAccountQuery,
    private val customerProfileStore: CustomerProfileStore,
    private val providerProfileStore: ProviderProfileStore,
    private val verificationStore: MarketplaceVerificationStore,
) {
    @Transactional(readOnly = true)
    fun customer(accountId: UUID): CustomerOnboardingStatus {
        if (!identityAccountQuery.hasRole(accountId, AccountRole.CUSTOMER)) throw ProfileRoleRequiredException()
        val accountStatus = identityAccountQuery.accountStatus(accountId) ?: throw ProfileRoleRequiredException()
        val contact = identityAccountQuery.accountContact(accountId) ?: throw ProfileRoleRequiredException()
        val profile = customerProfileStore.findByAccountId(accountId)
        val verification = verificationStore.customerVerification(accountId)
            ?: throw com.skilledservices.platform.profiles.domain.VerificationNotFoundException()
        val requirements = CustomerSetupRequirements(
            fullNameProvided = !profile?.fullName.isNullOrBlank(),
            dateOfBirthProvided = profile?.dateOfBirth != null,
            genderSelected = profile?.gender != null,
            serviceAreaSelected = !profile?.serviceAreaId.isNullOrBlank(),
            preferredLanguageSelected = !profile?.preferredLanguage.isNullOrBlank(),
            requiredContactVerified = contact.requiredContactVerified,
        )
        val setupStatus = when {
            requirements.complete -> SetupStatus.COMPLETE
            requirements.fullNameProvided || requirements.dateOfBirthProvided || requirements.genderSelected ||
                requirements.serviceAreaSelected || requirements.preferredLanguageSelected ||
                requirements.requiredContactVerified -> SetupStatus.IN_PROGRESS
            else -> SetupStatus.NOT_STARTED
        }
        return CustomerOnboardingStatus(
            accountStatus = accountStatus,
            role = AccountRole.CUSTOMER,
            setupStatus = setupStatus,
            setupComplete = requirements.complete,
            marketplaceEligible = verification.status == MarketplaceVerificationStatus.APPROVED,
            contactVerification = ContactVerificationStatus(contact.emailVerified, contact.phoneVerified),
            requirements = requirements,
            verificationStatus = verification.status,
            verificationSubmittedAt = verification.submittedAt,
        )
    }

    @Transactional(readOnly = true)
    fun provider(accountId: UUID): ProviderOnboardingStatus {
        if (!identityAccountQuery.hasRole(accountId, AccountRole.SERVICE_PROVIDER)) throw ProfileRoleRequiredException()
        val accountStatus = identityAccountQuery.accountStatus(accountId) ?: throw ProfileRoleRequiredException()
        val contact = identityAccountQuery.accountContact(accountId) ?: throw ProfileRoleRequiredException()
        val profile = providerProfileStore.findByAccountId(accountId)
        val verification = verificationStore.findByAccountIdAndSubjectType(accountId, MarketplaceSubjectType.PROVIDER)
            ?: throw com.skilledservices.platform.profiles.domain.VerificationNotFoundException()
        val requirements = ProviderSetupRequirements(
            fullNameProvided = !profile?.fullName.isNullOrBlank(),
            dateOfBirthProvided = profile?.dateOfBirth != null,
            genderSelected = profile?.gender != null,
            professionalProfileProvided = profile != null && profile.professionalDescription.isNotBlank() &&
                profile.skills.isNotEmpty() && profile.serviceArea.isNotBlank() && profile.pricingSummary.isNotBlank(),
            requiredContactVerified = contact.requiredContactVerified,
        )
        val anyProgress = requirements.fullNameProvided || requirements.dateOfBirthProvided || requirements.genderSelected ||
            requirements.professionalProfileProvided || requirements.requiredContactVerified
        return ProviderOnboardingStatus(
            accountStatus = accountStatus,
            role = AccountRole.SERVICE_PROVIDER,
            setupStatus = when {
                requirements.complete -> SetupStatus.COMPLETE
                anyProgress -> SetupStatus.IN_PROGRESS
                else -> SetupStatus.NOT_STARTED
            },
            setupComplete = requirements.complete,
            marketplaceEligible = verification.status == MarketplaceVerificationStatus.APPROVED,
            contactVerification = ContactVerificationStatus(contact.emailVerified, contact.phoneVerified),
            requirements = requirements,
            verificationStatus = verification.status,
            verificationSubmittedAt = verification.submittedAt,
        )
    }

}
