package com.skilledservices.platform.profiles.application

import com.skilledservices.platform.shared.text.searchKey
import org.springframework.stereotype.Component

@Component
class ProviderServiceAreaMatcher(catalog: AddisAbabaDistrictCatalog) {
    private val districtNames = catalog.districts.associateWith { listOf(it.name.searchKey(), it.nameAm.searchKey()) }

    fun districtsFor(serviceArea: String): List<AddisAbabaDistrict> = matchingDistricts(serviceArea.searchKey())

    fun isCitywide(serviceArea: String): Boolean = serviceArea.searchKey() in citywideAreas

    fun searchFields(serviceArea: String): List<String> =
        listOf(serviceArea) + districtsFor(serviceArea).flatMap { listOf(it.name, it.nameAm) } +
            if (isCitywide(serviceArea)) citywideFields else emptyList()

    fun covers(providerArea: String, requestedArea: String): Boolean {
        val offered = providerArea.searchKey()
        val requested = requestedArea.searchKey()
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

    companion object {
        private val citywideFields = listOf("Addis Ababa", "All Addis Ababa", "አዲስ አበባ", "መላ አዲስ አበባ")
        private val citywideAreas = (citywideFields + listOf(
            "Addis Ababa City", "Addis Ababa Ethiopia", "አዲስ አበባ ከተማ", "አዲስ አበባ ኢትዮጵያ",
            "በመላ አዲስ አበባ", "ሁሉም አዲስ አበባ", "በመላው አዲስ አበባ", "መላው አዲስ አበባ",
            "አዲስ አበባ በሙሉ", "በአዲስ አበባ በሙሉ",
        )).map(String::searchKey).toSet()
    }
}
