package com.skilledservices.platform.identity.application

import com.skilledservices.platform.communication.domain.AccountPreferencesStore
import com.skilledservices.platform.identity.domain.*
import com.skilledservices.platform.profiles.application.AddisAbabaDistrictCatalog
import com.skilledservices.platform.profiles.application.VerificationRegistrationPort
import com.skilledservices.platform.profiles.domain.CustomerProfile
import com.skilledservices.platform.profiles.domain.CustomerProfileStore
import com.skilledservices.platform.profiles.domain.MarketplaceSubjectType
import com.skilledservices.platform.profiles.domain.ProviderProfileStore
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.time.Clock
import java.time.Instant
import java.util.UUID

@Service
class ProviderMarketplaceModeService(
    private val accounts: AccountStore,
    private val auth: AuthService,
    private val providers: ProviderProfileStore,
    private val customers: CustomerProfileStore,
    private val verifications: VerificationRegistrationPort,
    private val districts: AddisAbabaDistrictCatalog,
    private val preferences: AccountPreferencesStore,
    private val clock: Clock,
) {
    @Transactional
    fun switch(accountId: UUID, credentialVersion: Int?, mode: AccountRole, context: ClientContext): AuthResult {
        val account = accounts.findByIdForUpdate(accountId) ?: throw MarketplaceModeSessionExpiredException()
        if (account.status != AccountStatus.ACTIVE || account.credentialVersion != credentialVersion) {
            throw MarketplaceModeSessionExpiredException()
        }
        if (!account.canSwitchMarketplaceMode) throw MarketplaceModeForbiddenException()
        if (mode !in setOf(AccountRole.CUSTOMER, AccountRole.SERVICE_PROVIDER)) throw MarketplaceModeInvalidException()
        if (account.activeRoles == setOf(mode)) return auth.createAuthenticatedSession(account, context)

        val now = clock.instant()
        val roles = if (mode == AccountRole.CUSTOMER) account.roles + AccountRole.CUSTOMER else account.roles
        if (mode == AccountRole.CUSTOMER) initializeCustomer(account, now)
        val updated = accounts.save(account.copy(
            roles = roles, marketplaceMode = mode, credentialVersion = account.credentialVersion + 1, updatedAt = now,
        ))
        return auth.createAuthenticatedSession(updated, context)
    }

    private fun initializeCustomer(account: Account, now: Instant) {
        if (customers.findByAccountId(account.id) == null) {
            val provider = providers.findByAccountId(account.id)
            val district = provider?.serviceArea?.let(districts::findByName)
            val fullName = provider?.fullName.orEmpty()
            val language = preferences.findByAccountId(account.id)?.preferredLanguage?.name ?: "EN"
            customers.save(CustomerProfile(
                account.id, fullName, district?.id.orEmpty(), district?.name.orEmpty(), language,
                provider?.profilePhotoObjectId,
                fullName.isNotBlank() && district != null && provider.dateOfBirth != null && provider.gender != null &&
                    account.toContactSnapshot().requiredContactVerified,
                now, now,
                provider?.dateOfBirth,
                provider?.gender,
            ))
        }
        if (verifications.findByAccountId(account.id).none { it.subjectType == MarketplaceSubjectType.CUSTOMER }) {
            verifications.initializePending(account.id, MarketplaceSubjectType.CUSTOMER, now)
        }
    }
}
