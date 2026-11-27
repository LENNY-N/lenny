package com.skilledservices.platform.marketplace.domain

import java.time.Instant
import java.util.UUID

data class ServiceCategory(
    val id: UUID,
    val parentId: UUID?,
    val nameEn: String,
    val nameAm: String,
    val description: String?,
    val active: Boolean,
    val createdAt: Instant,
    val updatedAt: Instant,
    val descriptionAm: String? = null,
)

internal fun ServiceCategory.searchFields() = listOf(nameEn, nameAm, description, descriptionAm)

data class ProviderCategoryAssignment(
    val providerId: UUID,
    val categoryId: UUID,
    val createdAt: Instant,
)

interface ServiceCategoryStore {
    fun save(category: ServiceCategory): ServiceCategory
    fun findById(id: UUID): ServiceCategory?
    fun findAll(): List<ServiceCategory>
    fun existsByParentAndNameEn(parentId: UUID?, normalizedNameEn: String, excludingId: UUID? = null): Boolean
}

private val recurringServiceCategories = setOf(
    UUID.fromString("10000000-0000-4000-8000-000000000003"),
    UUID.fromString("10000000-0000-4000-8000-000000000009"),
)

fun ServiceCategoryStore.supportsWeeklySessions(categoryId: UUID): Boolean {
    val category = findById(categoryId) ?: return false
    val root = category.parentId?.let(::findById) ?: category
    return root.id in recurringServiceCategories || root.nameEn.trim().lowercase() in setOf("tutoring", "house cleaning")
}

interface ProviderCategoryStore {
    fun replace(providerId: UUID, assignments: List<ProviderCategoryAssignment>): List<ProviderCategoryAssignment>
    fun findByProviderId(providerId: UUID): List<ProviderCategoryAssignment>
    fun findByProviderIds(providerIds: Set<UUID>): List<ProviderCategoryAssignment> =
        providerIds.flatMap(::findByProviderId)
    fun findByCategoryIds(categoryIds: Set<UUID>): List<ProviderCategoryAssignment>
}

open class MarketplaceException(val code: String, message: String) : RuntimeException(message)
class CategoryNotFoundException : MarketplaceException("CATEGORY_NOT_FOUND", "Service category was not found")
class CategoryInactiveException : MarketplaceException("CATEGORY_INACTIVE", "Service category is inactive")
class CategoryInvalidException(message: String) : MarketplaceException("CATEGORY_INVALID", message)
class CategoryDuplicateException : MarketplaceException("CATEGORY_DUPLICATE", "A category with this English name already exists under the same parent")
class ProviderNotPublicException : MarketplaceException("PROVIDER_NOT_PUBLICLY_AVAILABLE", "Provider was not found")
class UnsupportedProviderSortException : MarketplaceException("UNSUPPORTED_PROVIDER_SORT", "Unsupported provider sort")
class AiSuggestionUnavailableException : MarketplaceException("AI_SUGGESTION_UNAVAILABLE", "AI category suggestion is temporarily unavailable")
class AiSuggestionInvalidException : MarketplaceException("AI_SUGGESTION_INVALID", "AI returned an invalid category suggestion")
