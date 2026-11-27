package com.skilledservices.platform.shared.text

import java.text.Normalizer
import java.util.Locale

private val separators = Regex("[^\\p{L}\\p{M}\\p{N}]+")
private val amharicSpellings = buildMap {
    fun fold(variants: String, preferred: String) {
        variants.zip(preferred).forEach { (variant, letter) -> put(variant, letter) }
    }
    fold("ሐሑሒሓሔሕሖ", "ሀሁሂሃሄህሆ")
    fold("ኀኁኂኃኄኅኆ", "ሀሁሂሃሄህሆ")
    fold("ሠሡሢሣሤሥሦሧ", "ሰሱሲሳሴስሶሷ")
    fold("ዐዑዒዓዔዕዖ", "አኡኢኣኤእኦ")
    fold("ፀፁፂፃፄፅፆ", "ጸጹጺጻጼጽጾ")
}

internal fun String.searchKey(): String {
    val normalized = Normalizer.normalize(this, Normalizer.Form.NFKC).lowercase(Locale.ROOT)
    val spelling = buildString(normalized.length) {
        normalized.forEach { append(amharicSpellings[it] ?: it) }
    }
    return spelling.replace(separators, " ").trim()
}

internal class TextSearch(query: String?) {
    val enabled = !query.isNullOrBlank()
    private val terms = query.orEmpty().searchKey().split(' ').filter(String::isNotEmpty).distinct()

    fun matches(fields: Iterable<String?>): Boolean {
        if (!enabled) return true
        if (terms.isEmpty()) return false
        val candidates = fields.filterNotNull().map(String::searchKey)
        return terms.all { term -> candidates.any { it.contains(term) } }
    }
}
