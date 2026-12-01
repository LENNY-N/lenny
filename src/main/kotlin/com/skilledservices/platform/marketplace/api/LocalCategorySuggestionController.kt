package com.skilledservices.platform.marketplace.api

import com.skilledservices.platform.marketplace.application.LocalCategorySuggestionService
import io.swagger.v3.oas.annotations.Operation
import io.swagger.v3.oas.annotations.security.SecurityRequirement
import jakarta.validation.Valid
import org.springframework.security.access.prepost.PreAuthorize
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RestController
import java.util.UUID

data class LocalCategorySuggestionResponse(
    val status: String,
    val suggestedCategoryId: UUID? = null,
    val name: LocalizedCategoryName? = null,
    val reason: String? = null,
    val advisory: Boolean = true,
)

@RestController
@RequestMapping("/api/v1/customers/me/category-suggestions/local")
@PreAuthorize("hasRole('CUSTOMER')")
@SecurityRequirement(name = "bearerAuth")
class LocalCategorySuggestionController(
    private val suggestions: LocalCategorySuggestionService,
) {
    @PostMapping
    @Operation(summary = "Manually request a suggestion from the local bilingual category model")
    fun suggest(@Valid @RequestBody request: CategorySuggestionRequest): LocalCategorySuggestionResponse {
        val suggestion = suggestions.suggest(request.description)
        val category = suggestion.category ?: return LocalCategorySuggestionResponse("no_suggestion", reason = suggestion.reason)
        return LocalCategorySuggestionResponse("suggested", category.id, LocalizedCategoryName(category.nameEn, category.nameAm))
    }
}
