package com.skilledservices.platform.marketplace.application

import com.skilledservices.platform.marketplace.domain.CategoryInvalidException
import com.skilledservices.platform.marketplace.domain.ServiceCategory
import com.skilledservices.platform.marketplace.domain.ServiceCategoryStore
import org.springframework.stereotype.Service
import java.util.UUID

data class LocalWorkerSuggestion(val categoryId: UUID? = null, val reason: String? = null)

fun interface LocalCategorySuggestionPort {
    fun suggest(description: String, activeIds: List<UUID>): LocalWorkerSuggestion
}

data class LocalCategorySuggestion(val category: ServiceCategory? = null, val reason: String? = null)

@Service
class LocalCategorySuggestionService(
    private val categories: ServiceCategoryStore,
    private val worker: LocalCategorySuggestionPort,
) {
    fun suggest(description: String): LocalCategorySuggestion {
        val clean = description.trim()
        if (clean.length !in 10..4000) throw CategoryInvalidException("description must contain 10 to 4000 characters")
        val active = categories.findAll().filter { it.active && it.parentId == null }.associateBy { it.id }
        if (active.isEmpty()) return LocalCategorySuggestion(reason = "category_unavailable")
        val suggestion = worker.suggest(clean, active.keys.toList())
        val categoryId = suggestion.categoryId ?: return LocalCategorySuggestion(reason = suggestion.reason)
        val category = active[categoryId] ?: return LocalCategorySuggestion(reason = "category_unavailable")
        return LocalCategorySuggestion(category)
    }
}
