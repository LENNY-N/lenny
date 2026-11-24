package com.skilledservices.platform.profiles.application

import org.springframework.stereotype.Component

@Component
class ProviderServiceAreaMatcher(catalog: AddisAbabaDistrictCatalog) {
    private val districtNames = catalog.districts.map { normalize(it.name) }

    fun covers(providerArea: String, requestedArea: String): Boolean {
        val offered = normalize(providerArea)
        val requested = normalize(requestedArea)
        if (offered.isEmpty() || requested.isEmpty()) return false
        if (offered == requested) return true

        val offeredDistricts = districtNames.filter { " $it " in " $offered " }
        val requestedDistricts = districtNames.filter { " $it " in " $requested " }
        val offeredCitywide = offered in citywideAreas
        val requestedCitywide = requested in citywideAreas
        return offeredDistricts.any { it in requestedDistricts } ||
            (offeredCitywide && (requestedCitywide || requestedDistricts.isNotEmpty())) ||
            (requestedCitywide && offeredDistricts.isNotEmpty())
    }

    private fun normalize(value: String) = value.lowercase().replace(separators, " ").trim()

    companion object {
        private val separators = Regex("[^\\p{L}\\p{M}\\p{N}]+")
        private val citywideAreas = setOf("addis ababa", "all addis ababa", "addis ababa city", "addis ababa ethiopia", "አዲስ አበባ")
    }
}
