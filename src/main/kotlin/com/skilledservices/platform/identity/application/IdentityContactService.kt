package com.skilledservices.platform.identity.application

import com.skilledservices.platform.identity.domain.AccountNotFoundException
import com.skilledservices.platform.identity.domain.AccountGender
import com.skilledservices.platform.identity.domain.AccountStore
import com.skilledservices.platform.identity.domain.ContactEmailMismatchException
import com.skilledservices.platform.identity.domain.DuplicateContactException
import com.skilledservices.platform.identity.domain.MarketplaceModeContactReadOnlyException
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.util.UUID

data class AccountContactSnapshot(
    val email: String?,
    val emailVerified: Boolean,
    val phone: String?,
    val phoneVerified: Boolean,
    val createdAt: Instant,
    val updatedAt: Instant,
    val dateOfBirth: LocalDate? = null,
    val gender: AccountGender? = null,
) {
    val requiredContactVerified: Boolean
        get() = (email != null && emailVerified) || (phone != null && phoneVerified)
    val demographicsProvided: Boolean
        get() = dateOfBirth != null && gender != null
}

@Service
class IdentityContactService(
    private val accountStore: AccountStore,
    private val emailVerificationIssuance: EmailVerificationIssuancePort,
    private val clock: Clock,
) {
    @Transactional
    fun updateCustomerContact(accountId: UUID, expectedEmail: String?, requestedPhone: String?): AccountContactSnapshot {
        val account = accountStore.findByIdForUpdate(accountId) ?: throw AccountNotFoundException()
        if (account.canSwitchMarketplaceMode) {
            if ((expectedEmail != null && expectedEmail.trim().lowercase() != account.email) ||
                (requestedPhone != null && requestedPhone.trim() != account.phone)
            ) throw MarketplaceModeContactReadOnlyException()
            return account.toContactSnapshot()
        }
        val email = expectedEmail?.trim()?.lowercase()?.takeIf { it.isNotEmpty() }
        if (email != account.email) throw ContactEmailMismatchException()

        val phone = requestedPhone?.trim()?.takeIf { it.isNotEmpty() }
        if (phone == account.phone) return account.toContactSnapshot()
        if (phone != null && accountStore.existsByPhone(phone)) throw DuplicateContactException("phone number")

        return accountStore.save(
            account.copy(
                phone = phone,
                phoneVerified = false,
                updatedAt = clock.instant(),
            ),
        ).toContactSnapshot()
    }

    @Transactional
    fun updateProviderContact(accountId: UUID, requestedEmail: String?, requestedPhone: String?): AccountContactSnapshot {
        val account = accountStore.findByIdForUpdate(accountId) ?: throw AccountNotFoundException()
        val email = requestedEmail?.trim()?.lowercase()?.takeIf { it.isNotEmpty() } ?: account.email
        val phone = requestedPhone?.trim()?.takeIf { it.isNotEmpty() } ?: account.phone
        val emailChanged = email != account.email
        val phoneChanged = phone != account.phone
        if (!emailChanged && !phoneChanged) return account.toContactSnapshot()
        if (emailChanged && email != null && accountStore.existsByEmail(email)) throw DuplicateContactException("email address")
        if (phoneChanged && phone != null && accountStore.existsByPhone(phone)) throw DuplicateContactException("phone number")

        val saved = accountStore.save(
            account.copy(
                email = email,
                phone = phone,
                emailVerified = if (emailChanged) false else account.emailVerified,
                phoneVerified = if (phoneChanged) false else account.phoneVerified,
                updatedAt = clock.instant(),
                emailLoginVerificationRequired = if (emailChanged && email != null) true else account.emailLoginVerificationRequired,
            ),
        )
        if (emailChanged && email != null) emailVerificationIssuance.issueForChangedEmail(accountId)
        return saved.toContactSnapshot()
    }
}

internal fun com.skilledservices.platform.identity.domain.Account.toContactSnapshot() = AccountContactSnapshot(
    email = email,
    emailVerified = emailVerified,
    phone = phone,
    phoneVerified = phoneVerified,
    createdAt = createdAt,
    updatedAt = updatedAt,
    dateOfBirth = dateOfBirth,
    gender = gender,
)
