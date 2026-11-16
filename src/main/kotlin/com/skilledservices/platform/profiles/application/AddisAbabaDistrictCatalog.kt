package com.skilledservices.platform.profiles.application

import org.springframework.stereotype.Component

data class AddisAbabaDistrict(
    val id: String,
    val name: String,
)

@Component
class AddisAbabaDistrictCatalog {
    val districts: List<AddisAbabaDistrict> = listOf(
        AddisAbabaDistrict("addis-ketema", "Addis Ketema"),
        AddisAbabaDistrict("akaki-kaliti", "Akaki Kaliti"),
        AddisAbabaDistrict("arada", "Arada"),
        AddisAbabaDistrict("bole", "Bole"),
        AddisAbabaDistrict("gullele", "Gullele"),
        AddisAbabaDistrict("kirkos", "Kirkos"),
        AddisAbabaDistrict("kolfe-keraniyo", "Kolfe Keraniyo"),
        AddisAbabaDistrict("lemi-kura", "Lemi Kura"),
        AddisAbabaDistrict("lideta", "Lideta"),
        AddisAbabaDistrict("nifas-silik-lafto", "Nifas Silik Lafto"),
        AddisAbabaDistrict("yeka", "Yeka"),
    )

    private val districtsById = districts.associateBy(AddisAbabaDistrict::id)
    private val legacyIds = mapOf(
        "bole-medhanialem" to "bole",
    )

    fun findById(id: String): AddisAbabaDistrict? = districtsById[id]

    fun findByIdOrLegacyId(id: String): AddisAbabaDistrict? =
        findById(id) ?: legacyIds[id]?.let(districtsById::get)
}
