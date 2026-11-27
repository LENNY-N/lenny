package com.skilledservices.platform.profiles.application

import com.skilledservices.platform.shared.text.TextSearch
import com.skilledservices.platform.shared.text.searchKey
import org.springframework.stereotype.Component

data class AddisAbabaDistrict(
    val id: String,
    val name: String,
    val nameAm: String,
)

@Component
class AddisAbabaDistrictCatalog {
    val districts: List<AddisAbabaDistrict> = listOf(
        AddisAbabaDistrict("addis-ketema", "Addis Ketema", "አዲስ ከተማ"),
        AddisAbabaDistrict("akaki-kaliti", "Akaki Kaliti", "አቃቂ ቃሊቲ"),
        AddisAbabaDistrict("arada", "Arada", "አራዳ"),
        AddisAbabaDistrict("bole", "Bole", "ቦሌ"),
        AddisAbabaDistrict("gullele", "Gullele", "ጉለሌ"),
        AddisAbabaDistrict("kirkos", "Kirkos", "ቂርቆስ"),
        AddisAbabaDistrict("kolfe-keraniyo", "Kolfe Keraniyo", "ኮልፌ ቀራኒዮ"),
        AddisAbabaDistrict("lemi-kura", "Lemi Kura", "ለሚ ኩራ"),
        AddisAbabaDistrict("lideta", "Lideta", "ልደታ"),
        AddisAbabaDistrict("nifas-silik-lafto", "Nifas Silik Lafto", "ንፋስ ስልክ ላፍቶ"),
        AddisAbabaDistrict("yeka", "Yeka", "የካ"),
    )

    private val districtsById = districts.associateBy(AddisAbabaDistrict::id)
    private val legacyIds = mapOf(
        "bole-medhanialem" to "bole",
    )

    fun search(query: String?): List<AddisAbabaDistrict> {
        val search = TextSearch(query)
        return districts.filter { search.matches(listOf(it.id, it.name, it.nameAm)) }
    }

    fun findByName(name: String): AddisAbabaDistrict? {
        val key = name.searchKey()
        return districts.firstOrNull { it.name.searchKey() == key || it.nameAm.searchKey() == key }
    }

    fun findById(id: String): AddisAbabaDistrict? = districtsById[id]

    fun findByIdOrLegacyId(id: String): AddisAbabaDistrict? =
        findById(id) ?: legacyIds[id]?.let(districtsById::get)
}
