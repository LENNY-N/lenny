package com.skilledservices.platform.profiles.application

import org.springframework.stereotype.Component

@Component
class ProviderServiceAreaMatcher(catalog: AddisAbabaDistrictCatalog) {
    private val districtNames = catalog.districts.associateWith { listOf(normalize(it.name), normalize(it.nameAm)) }

    fun districtsFor(serviceArea: String): List<AddisAbabaDistrict> = matchingDistricts(normalize(serviceArea))

    fun isCitywide(serviceArea: String): Boolean = normalize(serviceArea) in citywideAreas

    fun covers(providerArea: String, requestedArea: String): Boolean {
        val offered = normalize(providerArea)
        val requested = normalize(requestedArea)
        if (offered.isEmpty() || requested.isEmpty()) return false
        if (offered == requested) return true

        val offeredDistricts = matchingDistricts(offered)
        val requestedDistricts = matchingDistricts(requested)
        val offeredCitywide = offered in citywideAreas
        val requestedCitywide = requested in citywideAreas
        return offeredDistricts.any { it in requestedDistricts } ||
            (offeredCitywide && (requestedCitywide || requestedDistricts.isNotEmpty())) ||
            (requestedCitywide && offeredDistricts.isNotEmpty())
    }

    private fun matchingDistricts(normalizedArea: String): List<AddisAbabaDistrict> =
        districtNames.filterValues { names -> names.any { " $it " in " $normalizedArea " } }.keys.toList()

    private fun normalize(value: String) = value.lowercase().replace(separators, " ").trim()

    companion object {
        private val separators = Regex("[^\\p{L}\\p{M}\\p{N}]+")
        private val citywideAreas = setOf("addis ababa", "all addis ababa", "addis ababa city", "addis ababa ethiopia", "አዲስ አበባ")
    }
}
