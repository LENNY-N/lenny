package com.skilledservices.platform.marketplace.application

import com.skilledservices.platform.identity.application.IdentityAccountQuery
import com.skilledservices.platform.identity.domain.AccountGender
import com.skilledservices.platform.identity.domain.AccountRole
import com.skilledservices.platform.marketplace.domain.*
import com.skilledservices.platform.profiles.application.AddisAbabaDistrict
import com.skilledservices.platform.profiles.application.ProviderServiceAreaMatcher
import com.skilledservices.platform.profiles.application.DiscoverableProviderProfile
import com.skilledservices.platform.profiles.application.ProviderDiscoveryProfileQuery
import com.skilledservices.platform.profiles.application.ProviderEligibilityService
import com.skilledservices.platform.profiles.domain.AvailabilityRange
import com.skilledservices.platform.shared.api.PageResponse
import com.skilledservices.platform.shared.text.TextSearch
import com.skilledservices.platform.booking.application.ProviderBookingAvailabilityQuery
import com.skilledservices.platform.booking.application.ProviderBookingReliabilityQuery
import com.skilledservices.platform.booking.application.ProviderBookingReliability
import com.skilledservices.platform.feedback.domain.ProviderRatingAggregate
import com.skilledservices.platform.feedback.domain.ProviderRatingQuery
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.math.BigDecimal
import java.time.Clock
import java.time.Duration
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.util.Locale
import java.util.UUID

data class CategoryCommand(val parentId: UUID?, val nameEn: String, val nameAm: String, val description: String?, val active: Boolean,
    val descriptionAm: String? = null, val subcategories: List<SubcategoryCommand> = emptyList())

data class SubcategoryCommand(val nameEn: String, val nameAm: String, val description: String?, val active: Boolean,
    val descriptionAm: String? = null)
data class CategoryUpdateCommand(val nameEn: String?, val nameAm: String?, val description: String?, val active: Boolean?, val descriptionAm: String? = null)
data class CategoryTree(val category: ServiceCategory, val subcategories: List<ServiceCategory>)

@Service
class CategoryService(
    private val store: ServiceCategoryStore,
    private val identity: IdentityAccountQuery,
    private val clock: Clock,
) {
    @Transactional
    fun create(adminId: UUID, command: CategoryCommand): ServiceCategory {
        requireAdmin(adminId)
        if (command.subcategories.size > 50 || (command.parentId != null && command.subcategories.isNotEmpty()))
            throw CategoryInvalidException("Only root categories can contain up to 50 subcategories")
        command.parentId?.let { parentId ->
            val parent = store.findById(parentId) ?: throw CategoryNotFoundException()
            if (parent.parentId != null) throw CategoryInvalidException("Only one subcategory level is supported")
        }
        val en = clean(command.nameEn, "English name")
        val am = clean(command.nameAm, "Amharic name")
        if (store.existsByParentAndNameEn(command.parentId, en.lowercase())) throw CategoryDuplicateException()
        val now = clock.instant()
        val category = store.save(ServiceCategory(UUID.randomUUID(), command.parentId, en, am, cleanOptional(command.description, 1000),
            command.active, now, now, cleanOptional(command.descriptionAm, 1000)))
        command.subcategories.forEach { child ->
            create(adminId, CategoryCommand(category.id, child.nameEn, child.nameAm, child.description, child.active, child.descriptionAm))
        }
        return category
    }

    @Transactional
    fun update(adminId: UUID, id: UUID, command: CategoryUpdateCommand): ServiceCategory {
        requireAdmin(adminId)
        val existing = store.findById(id) ?: throw CategoryNotFoundException()
        val en = command.nameEn?.let { clean(it, "English name") } ?: existing.nameEn
        val am = command.nameAm?.let { clean(it, "Amharic name") } ?: existing.nameAm
        if (store.existsByParentAndNameEn(existing.parentId, en.lowercase(), id)) throw CategoryDuplicateException()
        return store.save(existing.copy(
            nameEn = en,
            nameAm = am,
            description = command.description?.let { cleanOptional(it, 1000) } ?: existing.description,
            descriptionAm = if (command.descriptionAm == null) existing.descriptionAm else cleanOptional(command.descriptionAm, 1000),
            active = command.active ?: existing.active,
            updatedAt = clock.instant(),
        ))
    }

    @Transactional(readOnly = true)
    fun adminList(adminId: UUID) = identity.hasRole(adminId, AccountRole.ADMIN).also { if (!it) throw CategoryNotFoundException() }.let { store.findAll().sortedBy { c -> c.nameEn.lowercase() } }

    @Transactional(readOnly = true)
    fun publicTree(query: String? = null): List<CategoryTree> {
        val search = TextSearch(query)
        val byParent = store.findAll().filter { it.active }.sortedBy { it.nameEn.lowercase() }.groupBy { it.parentId }
        return byParent[null].orEmpty().mapNotNull { root ->
            val children = byParent[root.id].orEmpty()
            val rootFields = root.searchFields()
            if (search.matches(rootFields)) CategoryTree(root, children)
            else children.filter { search.matches(rootFields + it.searchFields()) }.takeIf { it.isNotEmpty() }
                ?.let { CategoryTree(root, it) }
        }
    }

    @Transactional(readOnly = true)
    fun publicGet(id: UUID): CategoryTree {
        val category = store.findById(id)?.takeIf { it.active } ?: throw CategoryNotFoundException()
        return CategoryTree(category, store.findAll().filter { it.active && it.parentId == id }.sortedBy { it.nameEn.lowercase() })
    }

    private fun requireAdmin(id: UUID) { if (!identity.hasRole(id, AccountRole.ADMIN)) throw CategoryNotFoundException() }
    private fun clean(value: String, label: String): String = value.trim().also { if (it.length !in 2..120) throw CategoryInvalidException("$label must contain 2 to 120 characters") }
    private fun cleanOptional(value: String?, max: Int) = value?.trim()?.takeIf { it.isNotEmpty() }?.also { if (it.length > max) throw CategoryInvalidException("Description is too long") }
}

@Service
class ProviderCategoryService(
    private val categories: ServiceCategoryStore,
    private val assignments: ProviderCategoryStore,
    private val profiles: ProviderDiscoveryProfileQuery,
    private val identity: IdentityAccountQuery,
    private val clock: Clock,
) {
    @Transactional
    fun replace(providerId: UUID, categoryIds: Set<UUID>): List<ServiceCategory> {
        if (!identity.hasRole(providerId, AccountRole.SERVICE_PROVIDER) || profiles.findByProviderId(providerId) == null) throw ProviderNotPublicException()
        if (categoryIds.isEmpty() || categoryIds.size > 20) throw CategoryInvalidException("Between 1 and 20 categories are required")
        val selected = categoryIds.map { categories.findById(it) ?: throw CategoryNotFoundException() }
        if (selected.any { !it.active }) throw CategoryInactiveException()
        val now = clock.instant()
        assignments.replace(providerId, selected.map { ProviderCategoryAssignment(providerId, it.id, now) })
        return selected.sortedBy { it.nameEn.lowercase() }
    }

    @Transactional(readOnly = true)
    fun get(providerId: UUID): List<ServiceCategory> {
        if (!identity.hasRole(providerId, AccountRole.SERVICE_PROVIDER)) throw ProviderNotPublicException()
        return assignments.findByProviderId(providerId).mapNotNull { categories.findById(it.categoryId) }.sortedBy { it.nameEn.lowercase() }
    }
}

enum class ProviderDiscoveryGender {
    FEMALE, MALE;

    companion object {
        fun parse(value: String): ProviderDiscoveryGender =
            entries.firstOrNull { it.name == value.trim().uppercase(Locale.ROOT) }
                ?: throw CategoryInvalidException("gender must be FEMALE or MALE")

        fun fromAccount(gender: AccountGender?): ProviderDiscoveryGender? = when (gender) {
            AccountGender.FEMALE -> FEMALE
            AccountGender.MALE -> MALE
            null -> null
        }
    }
}

data class ProviderDiscoveryFilter(
    val categoryId: UUID?, val serviceArea: String?, val available: Boolean?, val minExperience: Int?,
    val requestedDate: LocalDate?, val startTime: LocalTime?, val endTime: LocalTime?, val pricingText: String?,
    val minRating: Double?, val sort: String, val page: Int, val size: Int, val query: String? = null,
    val budgetMax: BigDecimal? = null,
    val gender: ProviderDiscoveryGender? = null,
)

data class PublicProvider(
    val profile: DiscoverableProviderProfile,
    val categories: List<ServiceCategory>,
    val districts: List<AddisAbabaDistrict>,
    val coversAllAddisAbaba: Boolean,
    val verificationApproved: Boolean = true,
    val averageRating: Double? = null,
    val ratingCount: Long = 0,
    val recommendation: ProviderRecommendation? = null,
    val reliability: ProviderReliabilitySignals = ProviderReliabilitySignals(),
    val gender: ProviderDiscoveryGender? = null,
)

@Service
class ProviderDiscoveryService(
    private val profiles: ProviderDiscoveryProfileQuery,
    private val eligibility: ProviderEligibilityService,
    private val identity: IdentityAccountQuery,
    private val categoryStore: ServiceCategoryStore,
    private val assignmentStore: ProviderCategoryStore,
    private val bookingAvailability: ProviderBookingAvailabilityQuery,
    private val ratings: ProviderRatingQuery,
    private val serviceAreas: ProviderServiceAreaMatcher,
    private val bookingReliability: ProviderBookingReliabilityQuery,
    private val invitationResponses: ProviderInvitationResponseQuery,
    private val clock: Clock,
) {
    @Transactional(readOnly = true)
    fun search(filter: ProviderDiscoveryFilter, excludedProviderId: UUID? = null): PageResponse<PublicProvider> {
        if (filter.page < 0 || filter.size !in 1..100) throw CategoryInvalidException("page must be non-negative and size must be between 1 and 100")
        if (filter.minExperience != null && filter.minExperience !in 0..80) throw CategoryInvalidException("minExperience must be between 0 and 80")
        if (filter.minRating != null && filter.minRating !in 1.0..5.0) throw CategoryInvalidException("minRating must be between 1 and 5")
        if ((filter.startTime == null) != (filter.endTime == null) || (filter.startTime != null && filter.startTime >= filter.endTime)) throw CategoryInvalidException("A valid availability time range is required")
        val recommend = filter.sort == "recommended"
        if (recommend) validateRecommendation(filter)
        val allowedCategories = filter.categoryId?.let(::categoryAndChildren)
        val search = TextSearch(filter.query)
        val allProfiles = profiles.findAll().filterNot { it.providerId == excludedProviderId }
        val providerIds = allProfiles.map { it.providerId }.toSet()
        val activeAccounts = identity.activeAccountGenders(providerIds)
            .mapValues { (_, gender) -> ProviderDiscoveryGender.fromAccount(gender) }
        val eligibleProviders = eligibility.eligibleProviderIds(providerIds)
        val categoryMap = categoryStore.findAll().associateBy { it.id }
        val assignments = assignmentStore.findByProviderIds(providerIds).groupBy { it.providerId }
        val ratingMap = ratings.aggregates(providerIds)
        var results = allProfiles.mapNotNull { profile ->
            val providerId = profile.providerId
            val gender = activeAccounts[providerId]
            if (providerId !in activeAccounts || providerId !in eligibleProviders ||
                (filter.gender != null && gender != filter.gender)) null
            else publicProvider(profile, ratingMap[providerId], assignments[providerId].orEmpty(), categoryMap, gender)
        }
        results = results.filter { result ->
            (allowedCategories == null || result.categories.any { it.id in allowedCategories }) &&
                (filter.serviceArea.isNullOrBlank() || serviceAreas.covers(result.profile.serviceArea, filter.serviceArea)) &&
                (!recommend || result.profile.available) &&
                (filter.available == null || result.profile.available == filter.available) &&
                (filter.minExperience == null || result.profile.experienceYears >= filter.minExperience) &&
                (filter.minRating == null || (result.averageRating != null && result.averageRating >= filter.minRating)) &&
                (filter.pricingText.isNullOrBlank() || result.profile.pricingSummary.contains(filter.pricingText.trim(), true)) &&
                (!search.enabled || search.matches(searchFields(result, categoryMap))) &&
                matchesAvailability(result.profile, filter)
        }
        val rankedHistory = if (recommend) bookingReliability.summaries(results.map { it.profile.providerId }.toSet()) else null
        results = when (filter.sort) {
            "recommended" -> rank(results, filter, rankedHistory.orEmpty())
            "updatedAt,desc" -> results.sortedWith(compareByDescending<PublicProvider> { it.profile.profileUpdatedAt }.thenBy { it.profile.providerId })
            "updatedAt,asc" -> results.sortedWith(compareBy<PublicProvider> { it.profile.profileUpdatedAt }.thenBy { it.profile.providerId })
            "experience,desc" -> results.sortedWith(compareByDescending<PublicProvider> { it.profile.experienceYears }.thenBy { it.profile.providerId })
            "experience,asc" -> results.sortedWith(compareBy<PublicProvider> { it.profile.experienceYears }.thenBy { it.profile.providerId })
            "rating,desc" -> results.sortedWith(compareByDescending<PublicProvider> { it.averageRating ?: -1.0 }.thenBy { it.profile.providerId })
            "rating,asc" -> results.sortedWith(compareBy<PublicProvider> { it.averageRating ?: Double.MAX_VALUE }.thenBy { it.profile.providerId })
            else -> throw UnsupportedProviderSortException()
        }
        val from = (filter.page.toLong() * filter.size).coerceAtMost(results.size.toLong()).toInt()
        val to = (from + filter.size).coerceAtMost(results.size)
        val totalPages = if (results.isEmpty()) 0 else (results.size + filter.size - 1) / filter.size
        val page = results.subList(from, to)
        return PageResponse(withReliability(page, rankedHistory), filter.page, filter.size, results.size.toLong(), totalPages, to < results.size)
    }

    @Transactional(readOnly = true)
    fun get(providerId: UUID, excludedProviderId: UUID? = null): PublicProvider {
        if (providerId == excludedProviderId) throw ProviderNotPublicException()
        return withReliability(listOf(getPublicProvider(providerId))).single()
    }

    private fun getPublicProvider(providerId: UUID): PublicProvider = profiles.findByProviderId(providerId)
        ?.let { publicProvider(it, ratings.aggregates(setOf(providerId))[providerId]) } ?: throw ProviderNotPublicException()

    @Transactional(readOnly = true)
    fun isDiscoverable(providerId: UUID): Boolean =
        profiles.findByProviderId(providerId)?.let { publicProvider(it, null) } != null

    @Transactional(readOnly = true)
    fun compare(ids: List<UUID>, excludedProviderId: UUID? = null): List<PublicProvider> {
        if (ids.distinct().size !in 2..5) throw CategoryInvalidException("Comparison requires 2 to 5 distinct provider IDs")
        if (excludedProviderId in ids) throw ProviderNotPublicException()
        return withReliability(ids.distinct().map(::getPublicProvider))
    }

    private fun publicProvider(profile: DiscoverableProviderProfile, rating: ProviderRatingAggregate?): PublicProvider? {
        val activeAccounts = identity.activeAccountGenders(setOf(profile.providerId))
        if (profile.providerId !in activeAccounts || !eligibility.isMarketplaceEligible(profile.providerId)) return null
        return publicProvider(profile, rating, assignmentStore.findByProviderId(profile.providerId),
            categoryStore.findAll().associateBy { it.id }, ProviderDiscoveryGender.fromAccount(activeAccounts[profile.providerId]))
    }

    private fun publicProvider(profile: DiscoverableProviderProfile, rating: ProviderRatingAggregate?,
        assignments: List<ProviderCategoryAssignment>, categoriesById: Map<UUID, ServiceCategory>,
        gender: ProviderDiscoveryGender?): PublicProvider? {
        val categories = assignments.mapNotNull { categoriesById[it.categoryId] }.filter { it.active }
        if (categories.isEmpty()) return null
        return PublicProvider(
            profile = profile,
            categories = categories.sortedBy { it.nameEn.lowercase() },
            districts = serviceAreas.districtsFor(profile.serviceArea),
            coversAllAddisAbaba = serviceAreas.isCitywide(profile.serviceArea),
            averageRating = rating?.averageRating,
            ratingCount = rating?.ratingCount ?: 0,
            gender = gender,
        )
    }

    private fun validateRecommendation(filter: ProviderDiscoveryFilter) {
        if (filter.categoryId == null || filter.serviceArea.isNullOrBlank()) {
            throw CategoryInvalidException("Recommendations require categoryId and serviceArea")
        }
        if (filter.available == false) throw CategoryInvalidException("Recommendations require available providers")
        if ((filter.requestedDate == null) != (filter.startTime == null)) {
            throw CategoryInvalidException("Recommendations require requestedDate, startTime and endTime together")
        }
        val budget = filter.budgetMax
        if (budget != null && (budget.signum() <= 0 || budget > BigDecimal("9999999999.99") || budget.stripTrailingZeros().scale() > 2)) {
            throw CategoryInvalidException("budgetMax must be a positive ETB amount with up to two decimal places")
        }
    }

    private fun withReliability(providers: List<PublicProvider>, rankedHistory: Map<UUID, ProviderBookingReliability>? = null): List<PublicProvider> {
        if (providers.isEmpty()) return providers
        val ids = providers.map { it.profile.providerId }.toSet()
        val bookings = rankedHistory ?: bookingReliability.summaries(ids)
        val responses = invitationResponses.summaries(ids, clock.instant().minus(Duration.ofDays(INVITATION_RESPONSE_WINDOW_DAYS.toLong())))
        return providers.map { provider ->
            val booking = bookings[provider.profile.providerId]
            val response = responses[provider.profile.providerId]
            provider.copy(reliability = ProviderReliabilitySignals(
                completedBookings = booking?.completed ?: 0,
                eligibleConcludedBookings = booking?.concluded ?: 0,
                completionRate = booking?.takeIf { it.concluded >= MIN_COMPLETION_SAMPLE }?.let { it.completed.toDouble() / it.concluded },
                invitationResponseSampleSize = response?.count ?: 0,
                typicalInvitationResponseSeconds = response?.takeIf { it.count >= MIN_INVITATION_RESPONSE_SAMPLE }?.medianSeconds,
            ))
        }
    }

    private fun rank(providers: List<PublicProvider>, filter: ProviderDiscoveryFilter,
        history: Map<UUID, ProviderBookingReliability>): List<PublicProvider> {
        val requestIsCitywide = serviceAreas.isCitywide(checkNotNull(filter.serviceArea))
        return providers.map { provider ->
            provider.copy(recommendation = scoreProvider(
                fullAreaMatch = provider.coversAllAddisAbaba == requestIsCitywide,
                averageRating = provider.averageRating,
                ratingCount = provider.ratingCount,
                experienceYears = provider.profile.experienceYears,
                startingRate = provider.profile.startingRateEtb,
                budgetMax = filter.budgetMax,
                reliability = history[provider.profile.providerId],
            ))
        }.sortedWith(compareByDescending<PublicProvider> { it.recommendation?.matchScore }.thenBy { it.profile.providerId })
    }

    private fun searchFields(provider: PublicProvider, categories: Map<UUID, ServiceCategory>): List<String?> {
        val profile = provider.profile
        return listOf(profile.fullName, profile.professionalTitle, profile.professionalDescription, profile.qualificationSummary,
            profile.portfolioSummary, profile.pricingSummary) + profile.skills + serviceAreas.searchFields(profile.serviceArea) +
            profile.qualifications.flatMap { listOf(it.title, it.issuer) } +
            profile.previousWork.flatMap { listOf(it.title, it.description) } +
            provider.categories.flatMap { it.searchFields() + categories[it.parentId]?.takeIf { parent -> parent.active }?.searchFields().orEmpty() }
    }

    private fun categoryAndChildren(categoryId: UUID): Set<UUID> {
        val category = categoryStore.findById(categoryId) ?: throw CategoryNotFoundException()
        if (!category.active) throw CategoryInactiveException()
        return categoryStore.findAll().filter { it.active && (it.id == categoryId || it.parentId == categoryId) }.map { it.id }.toSet()
    }

    private fun matchesAvailability(profile: DiscoverableProviderProfile, filter: ProviderDiscoveryFilter): Boolean {
        if (filter.requestedDate == null) return true
        if (!profile.available) return false
        val day = filter.requestedDate.dayOfWeek
        val declared = profile.availabilityRanges.any { it.dayOfWeek == day && contains(it, filter.startTime, filter.endTime) }
        if (!declared || filter.startTime == null || filter.endTime == null) return declared
        val start = filter.requestedDate.atTime(filter.startTime).atZone(ADDIS_ABABA).toInstant()
        val end = filter.requestedDate.atTime(filter.endTime).atZone(ADDIS_ABABA).toInstant()
        return !bookingAvailability.hasBlockingConflict(profile.providerId, start, end)
    }

    private fun contains(range: AvailabilityRange, start: LocalTime?, end: LocalTime?) = start == null || (range.startTime <= start && range.endTime >= end)

    companion object { private val ADDIS_ABABA = ZoneId.of("Africa/Addis_Ababa") }
}
