package com.skilledservices.platform.profiles

import com.skilledservices.platform.feedback.domain.CustomerRating
import com.skilledservices.platform.feedback.domain.CustomerRatingQuery
import com.skilledservices.platform.identity.application.AccountContactSnapshot
import com.skilledservices.platform.identity.application.IdentityAccountQuery
import com.skilledservices.platform.identity.application.IdentityContactService
import com.skilledservices.platform.identity.domain.Account
import com.skilledservices.platform.identity.domain.AccountRole
import com.skilledservices.platform.identity.domain.AccountStatus
import com.skilledservices.platform.identity.domain.AccountStore
import com.skilledservices.platform.marketplace.api.PublicProviderResponse
import com.skilledservices.platform.marketplace.api.toResponse
import com.skilledservices.platform.marketplace.application.PublicProvider
import com.skilledservices.platform.profiles.api.CustomerProfileRequest
import com.skilledservices.platform.profiles.api.ProviderProfileRequest
import com.skilledservices.platform.profiles.application.AddisAbabaDistrictCatalog
import com.skilledservices.platform.profiles.application.CustomerProfileCommand
import com.skilledservices.platform.profiles.application.OnboardingService
import com.skilledservices.platform.profiles.application.ProfileBackedProviderDiscoveryQuery
import com.skilledservices.platform.profiles.application.ProfileService
import com.skilledservices.platform.profiles.application.ProviderProfileCommand
import com.skilledservices.platform.profiles.application.ProviderWorkService
import com.skilledservices.platform.profiles.domain.CustomerProfile
import com.skilledservices.platform.profiles.domain.CustomerProfileStore
import com.skilledservices.platform.profiles.domain.Gender
import com.skilledservices.platform.profiles.domain.MarketplaceSubjectType
import com.skilledservices.platform.profiles.domain.MarketplaceVerification
import com.skilledservices.platform.profiles.domain.MarketplaceVerificationStatus
import com.skilledservices.platform.profiles.domain.MarketplaceVerificationStore
import com.skilledservices.platform.profiles.domain.ProfileInvalidException
import com.skilledservices.platform.profiles.domain.ProviderAvailability
import com.skilledservices.platform.profiles.domain.ProviderAvailabilityStore
import com.skilledservices.platform.profiles.domain.ProviderProfile
import com.skilledservices.platform.profiles.domain.ProviderProfileStore
import com.skilledservices.platform.profiles.domain.VerificationPage
import com.skilledservices.platform.requests.api.ProviderCustomerProfileResponse
import jakarta.validation.Validation
import org.junit.jupiter.api.Test
import org.mockito.Mockito.mock
import org.mockito.Mockito.`when`
import tools.jackson.databind.json.JsonMapper
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset
import java.util.UUID
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class ProfileDobGenderUnitTest {
    private val fixedInstant = Instant.parse("2026-12-08T12:00:00Z")
    private val fixedClock = Clock.fixed(fixedInstant, ZoneOffset.UTC)
    private val today = LocalDate.of(2026, 12, 8)
    private val mapper = JsonMapper.builder().findAndAddModules().build()
    private val validator = Validation.buildDefaultValidatorFactory().validator

    @Test
    fun `customer and provider profiles enforce 18+ past dateOfBirth and binary gender`() {
        val customerId = UUID.randomUUID()
        val providerId = UUID.randomUUID()
        val customerStore = InMemoryCustomerStore()
        val providerStore = InMemoryProviderStore()
        val accounts = mock(AccountStore::class.java)
        val work = mock(ProviderWorkService::class.java)
        val identityQuery = IdentityAccountQuery(accounts)
        val identityContact = mock(IdentityContactService::class.java)
        val ratings = mock(CustomerRatingQuery::class.java)

        val customerAccount = Account(
            customerId, "user@example.com", null, "hash", AccountStatus.ACTIVE,
            setOf(AccountRole.CUSTOMER), emailVerified = true, phoneVerified = false,
            credentialVersion = 1, createdAt = fixedInstant, updatedAt = fixedInstant,
        )
        val providerAccount = Account(
            providerId, "provider@example.com", null, "hash", AccountStatus.ACTIVE,
            setOf(AccountRole.SERVICE_PROVIDER), emailVerified = true, phoneVerified = false,
            credentialVersion = 1, createdAt = fixedInstant, updatedAt = fixedInstant,
        )
        val contact = AccountContactSnapshot("user@example.com", true, null, false, fixedInstant, fixedInstant)
        `when`(accounts.findById(customerId)).thenReturn(customerAccount)
        `when`(accounts.findById(providerId)).thenReturn(providerAccount)
        `when`(accounts.findByIdForUpdate(customerId)).thenReturn(customerAccount)
        `when`(accounts.findByIdForUpdate(providerId)).thenReturn(providerAccount)
        `when`(identityContact.updateCustomerContact(customerId, "user@example.com", null)).thenReturn(contact)
        `when`(identityContact.updateProviderContact(providerId, null, null)).thenReturn(contact)
        `when`(ratings.ratingForCustomer(customerId)).thenReturn(CustomerRating(null, 0))

        val service = ProfileService(
            customerStore, providerStore, accounts, work, identityQuery, identityContact,
            AddisAbabaDistrictCatalog(), ratings, fixedClock,
        )

        val invalidDobs = listOf(
            null,
            today.plusDays(1),            // future date
            today,                         // today (not in the past)
            today.minusYears(18).plusDays(1), // 17 years + 364 days boundary
            today.minusYears(120).minusDays(1), // > 120 years old
        )
        for (dob in invalidDobs) {
            assertFailsWith<ProfileInvalidException> {
                service.putCustomer(customerId, customerCmd(dob, Gender.FEMALE))
            }
            assertFailsWith<ProfileInvalidException> {
                service.putProvider(providerId, providerCmd(dob, Gender.MALE))
            }
        }

        // Missing gender rejected
        assertFailsWith<ProfileInvalidException> {
            service.putCustomer(customerId, customerCmd(today.minusYears(25), null))
        }
        assertFailsWith<ProfileInvalidException> {
            service.putProvider(providerId, providerCmd(today.minusYears(25), null))
        }

        // Exact 18th birthday succeeds and round-trips
        val exact18 = today.minusYears(18)
        val savedCustomer = service.putCustomer(customerId, customerCmd(exact18, Gender.FEMALE))
        assertEquals(exact18, savedCustomer.profile.dateOfBirth)
        assertEquals(Gender.FEMALE, savedCustomer.profile.gender)
        assertTrue(savedCustomer.setupComplete)
        assertEquals(exact18, service.getCustomer(customerId).profile.dateOfBirth)
        assertEquals(Gender.FEMALE, service.getCustomer(customerId).profile.gender)

        val savedProvider = service.putProvider(providerId, providerCmd(exact18, Gender.MALE))
        assertEquals(exact18, savedProvider.profile.dateOfBirth)
        assertEquals(Gender.MALE, savedProvider.profile.gender)
        assertTrue(savedProvider.setupComplete)
        assertEquals(exact18, service.getProvider(providerId).profile.dateOfBirth)
        assertEquals(Gender.MALE, service.getProvider(providerId).profile.gender)
    }

    @Test
    fun `onboarding status requires both dateOfBirth and gender`() {
        val customerId = UUID.randomUUID()
        val providerId = UUID.randomUUID()
        val customerStore = InMemoryCustomerStore()
        val providerStore = InMemoryProviderStore()
        val identityQuery = mock(IdentityAccountQuery::class.java)
        val contact = AccountContactSnapshot("user@example.com", true, null, false, fixedInstant, fixedInstant)

        `when`(identityQuery.hasRole(customerId, AccountRole.CUSTOMER)).thenReturn(true)
        `when`(identityQuery.hasRole(providerId, AccountRole.SERVICE_PROVIDER)).thenReturn(true)
        `when`(identityQuery.accountStatus(customerId)).thenReturn(AccountStatus.ACTIVE)
        `when`(identityQuery.accountStatus(providerId)).thenReturn(AccountStatus.ACTIVE)
        `when`(identityQuery.accountContact(customerId)).thenReturn(contact)
        `when`(identityQuery.accountContact(providerId)).thenReturn(contact)

        val verifications = DualVerificationStore(customerId, providerId, fixedInstant)
        val onboarding = OnboardingService(identityQuery, customerStore, providerStore, verifications)

        // Legacy customer profile without DOB/gender is incomplete
        customerStore.save(
            CustomerProfile(customerId, "Sara Tadesse", "bole", "Bole", "en", null, true, fixedInstant, fixedInstant, null, null),
        )
        val incompleteCustomer = onboarding.customer(customerId)
        assertFalse(incompleteCustomer.setupComplete)
        assertFalse(incompleteCustomer.requirements.dateOfBirthProvided)
        assertFalse(incompleteCustomer.requirements.genderSelected)

        // Adding DOB & gender completes setup
        customerStore.save(
            CustomerProfile(customerId, "Sara Tadesse", "bole", "Bole", "en", null, true, fixedInstant, fixedInstant, LocalDate.of(1995, 5, 15), Gender.FEMALE),
        )
        val completeCustomer = onboarding.customer(customerId)
        assertTrue(completeCustomer.setupComplete)
        assertTrue(completeCustomer.requirements.dateOfBirthProvided)
        assertTrue(completeCustomer.requirements.genderSelected)

        // Legacy provider profile without DOB/gender is incomplete
        providerStore.save(
            ProviderProfile(
                providerId, "Abebe Kebede", "Experienced residential electrician", setOf("Electrical"),
                5, "Bole", "Fixed quote", null, null, true, fixedInstant, fixedInstant,
                null, null, null, emptyList(), emptyList(), null, null,
            ),
        )
        val incompleteProvider = onboarding.provider(providerId)
        assertFalse(incompleteProvider.setupComplete)
        assertFalse(incompleteProvider.requirements.dateOfBirthProvided)
        assertFalse(incompleteProvider.requirements.genderSelected)

        providerStore.save(
            ProviderProfile(
                providerId, "Abebe Kebede", "Experienced residential electrician", setOf("Electrical"),
                5, "Bole", "Fixed quote", null, null, true, fixedInstant, fixedInstant,
                null, null, null, emptyList(), emptyList(), LocalDate.of(1990, 3, 10), Gender.MALE,
            ),
        )
        val completeProvider = onboarding.provider(providerId)
        assertTrue(completeProvider.setupComplete)
        assertTrue(completeProvider.requirements.dateOfBirthProvided)
        assertTrue(completeProvider.requirements.genderSelected)
    }

    @Test
    fun `public provider and provider-facing customer responses expose gender and never dateOfBirth`() {
        val providerId = UUID.randomUUID()
        val providerStore = InMemoryProviderStore()
        providerStore.save(
            ProviderProfile(
                providerId, "Abebe Kebede", "Experienced residential electrician", setOf("Electrical"),
                5, "Bole", "Fixed quote", null, null, true, fixedInstant, fixedInstant,
                null, null, null, emptyList(), emptyList(), LocalDate.of(1990, 3, 10), Gender.MALE,
            ),
        )
        val discoveryQuery = ProfileBackedProviderDiscoveryQuery(providerStore, EmptyAvailabilityStore())
        val discoverable = discoveryQuery.findByProviderId(providerId)!!
        assertEquals(Gender.MALE, discoverable.gender)

        val publicDto: PublicProviderResponse = PublicProvider(
            profile = discoverable,
            categories = emptyList(),
            districts = emptyList(),
            coversAllAddisAbaba = false,
        ).toResponse(includeDetails = true)
        val publicJson = mapper.writeValueAsString(publicDto)
        assertTrue(publicJson.contains(""""gender":"MALE""""))
        assertFalse(publicJson.contains("dateOfBirth"))
        assertFalse(publicJson.contains("1990-03-10"))

        val customerDto = ProviderCustomerProfileResponse(
            customerId = UUID.randomUUID(),
            fullName = "Sara Tadesse",
            gender = Gender.FEMALE,
            generalArea = "Bole",
            district = null,
            profilePhotoUrl = null,
            averageRating = 4.8,
            reviewCount = 3,
        )
        val customerJson = mapper.writeValueAsString(customerDto)
        assertTrue(customerJson.contains(""""gender":"FEMALE""""))
        assertFalse(customerJson.contains("dateOfBirth"))
    }

    @Test
    fun `request DTO validation rejects missing dateOfBirth or gender and invalid gender values`() {
        val missingCustomer = CustomerProfileRequest(
            fullName = "Sara Tadesse",
            email = "sara@example.com",
            phone = null,
            preferredLanguage = "en",
            serviceAreaId = "bole",
            dateOfBirth = null,
            gender = null,
        )
        val customerViolations = validator.validate(missingCustomer).map { it.propertyPath.toString() }.toSet()
        assertTrue("dateOfBirth" in customerViolations)
        assertTrue("gender" in customerViolations)

        val missingProvider = ProviderProfileRequest(
            fullName = "Abebe Kebede",
            professionalDescription = "Experienced residential electrician",
            skills = setOf("Electrical"),
            experienceYears = 5,
            serviceArea = "Bole",
            pricingSummary = "Fixed quote",
            dateOfBirth = null,
            gender = null,
        )
        val providerViolations = validator.validate(missingProvider).map { it.propertyPath.toString() }.toSet()
        assertTrue("dateOfBirth" in providerViolations)
        assertTrue("gender" in providerViolations)

        assertFailsWith<Exception> {
            mapper.readValue(
                """{"fullName":"Sara Tadesse","email":"sara@example.com","phone":null,"preferredLanguage":"en","serviceAreaId":"bole","dateOfBirth":"1995-05-15","gender":"OTHER"}""",
                CustomerProfileRequest::class.java,
            )
        }
        assertFailsWith<Exception> {
            mapper.readValue(
                """{"fullName":"Abebe Kebede","professionalDescription":"Experienced residential electrician","skills":["Electrical"],"experienceYears":5,"serviceArea":"Bole","pricingSummary":"Fixed quote","dateOfBirth":"1990-05-15","gender":""}""",
                ProviderProfileRequest::class.java,
            )
        }
    }

    private fun customerCmd(dob: LocalDate?, gender: Gender?) = CustomerProfileCommand(
        fullName = "Sara Tadesse",
        email = "user@example.com",
        phone = null,
        preferredLanguage = "en",
        serviceAreaId = "bole",
        serviceAreaName = null,
        dateOfBirth = dob,
        gender = gender,
    )

    private fun providerCmd(dob: LocalDate?, gender: Gender?) = ProviderProfileCommand(
        fullName = "Abebe Kebede",
        email = null,
        phone = null,
        professionalDescription = "Experienced residential electrical specialist",
        skills = setOf("Electrical"),
        experienceYears = 5,
        serviceArea = "Bole",
        pricingSummary = "Fixed quote",
        portfolioSummary = null,
        professionalTitle = null,
        qualificationSummary = null,
        startingRateEtb = null,
        qualifications = null,
        previousWork = null,
        dateOfBirth = dob,
        gender = gender,
    )
}

private class InMemoryCustomerStore : CustomerProfileStore {
    private val map = mutableMapOf<UUID, CustomerProfile>()
    override fun findByAccountId(accountId: UUID) = map[accountId]
    override fun save(profile: CustomerProfile) = profile.also { map[profile.accountId] = it }
}

private class InMemoryProviderStore : ProviderProfileStore {
    private val map = mutableMapOf<UUID, ProviderProfile>()
    override fun findByAccountId(accountId: UUID) = map[accountId]
    override fun findAll() = map.values.toList()
    override fun save(profile: ProviderProfile) = profile.also { map[profile.accountId] = it }
}

private class EmptyAvailabilityStore : ProviderAvailabilityStore {
    override fun findByProviderId(providerId: UUID): ProviderAvailability? = null
    override fun findByProviderIdForUpdate(providerId: UUID): ProviderAvailability? = null
    override fun findByProviderIds(providerIds: Set<UUID>): Map<UUID, ProviderAvailability> = emptyMap()
    override fun save(availability: ProviderAvailability) = availability
}

private class DualVerificationStore(
    customerId: UUID,
    providerId: UUID,
    now: Instant,
) : MarketplaceVerificationStore {
    private val items = listOf(
        MarketplaceVerification(UUID.randomUUID(), customerId, MarketplaceSubjectType.CUSTOMER, MarketplaceVerificationStatus.PENDING, null, null, null, null, now, now),
        MarketplaceVerification(UUID.randomUUID(), providerId, MarketplaceSubjectType.PROVIDER, MarketplaceVerificationStatus.PENDING, null, null, null, null, now, now),
    )

    override fun save(verification: MarketplaceVerification) = verification
    override fun findByAccountId(accountId: UUID) = items.filter { it.accountId == accountId }
    override fun findByAccountIdAndSubjectType(accountId: UUID, subjectType: MarketplaceSubjectType) =
        items.find { it.accountId == accountId && it.subjectType == subjectType }
    override fun findByAccountIdAndSubjectTypeForUpdate(accountId: UUID, subjectType: MarketplaceSubjectType) =
        findByAccountIdAndSubjectType(accountId, subjectType)
    override fun findById(id: UUID) = items.find { it.id == id }
    override fun findByIdForUpdate(id: UUID) = findById(id)
    override fun findAll(subjectType: MarketplaceSubjectType?, status: MarketplaceVerificationStatus?, page: Int, size: Int) =
        VerificationPage(items, page, size, items.size.toLong(), 1)
}
