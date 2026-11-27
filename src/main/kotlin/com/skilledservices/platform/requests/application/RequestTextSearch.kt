package com.skilledservices.platform.requests.application

import com.skilledservices.platform.marketplace.domain.ServiceCategory
import com.skilledservices.platform.marketplace.domain.searchFields
import com.skilledservices.platform.profiles.application.ProviderServiceAreaMatcher
import com.skilledservices.platform.requests.domain.ServiceRequest
import com.skilledservices.platform.shared.text.TextSearch
import java.util.UUID

internal fun ServiceRequest.matchesSearch(
    search: TextSearch,
    serviceAreas: ProviderServiceAreaMatcher,
    categories: Map<UUID, ServiceCategory>,
    includeExactLocation: Boolean = false,
): Boolean {
    if (!search.enabled) return true
    val category = categories[categoryId]
    val parent = category?.parentId?.let(categories::get)
    return search.matches(
        listOf(displayTitle, description, specialInstructions, exactLocation.takeIf { includeExactLocation }) +
            serviceAreas.searchFields(generalArea) + category?.searchFields().orEmpty() + parent?.searchFields().orEmpty(),
    )
}
