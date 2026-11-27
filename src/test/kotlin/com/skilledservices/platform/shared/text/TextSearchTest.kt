package com.skilledservices.platform.shared.text

import com.skilledservices.platform.profiles.application.AddisAbabaDistrictCatalog
import com.skilledservices.platform.profiles.application.ProviderServiceAreaMatcher
import org.junit.jupiter.api.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class TextSearchTest {
    @Test
    fun `folds common Amharic spellings and Ethiopic separators without changing stored text`() {
        val title = "የቧንቧ፡ሥራ"
        assertTrue(TextSearch("ስራ የቧንቧ").matches(listOf(title)))
        assertTrue(TextSearch("ጽዳት").matches(listOf("ፅዳት")))
        assertTrue(TextSearch("አዲስ አበባ").matches(listOf("ዐዲስ፡አበባ")))
        assertFalse(TextSearch("ቡና").matches(listOf("ቦና")))
        assertEquals("የቧንቧ፡ሥራ", title)
    }

    @Test
    fun `normalizes Unicode and mixed script search while requiring every term`() {
        assertTrue(TextSearch("ＰＬＵＭＢＩＮＧ፣ ቦሌ").matches(listOf("Plumbing", "ቦሌ")))
        assertTrue(TextSearch("Café").matches(listOf("Cafe\u0301")))
        assertFalse(TextSearch("plumbing ቦሌ").matches(listOf("Plumbing", "የካ")))
        assertFalse(TextSearch("።%%").matches(listOf("ቦሌ")))
        assertTrue(TextSearch("   ").matches(emptyList()))
    }

    @Test
    fun `matches district names in both languages and recognizes Amharic city coverage`() {
        val districts = AddisAbabaDistrictCatalog()
        val areas = ProviderServiceAreaMatcher(districts)
        assertEquals("bole", districts.findByName(" ቦሌ ")?.id)
        assertEquals("addis-ketema", districts.search("አዲስ፡ከተማ").single().id)
        assertTrue(areas.covers("በመላው፡አዲስ፡አበባ", "Bole"))
        assertTrue(areas.covers("All Addis Ababa", "ቦሌ"))
        assertTrue(areas.covers("ቦሌ፣ ቂርቆስ", "Kirkos"))
        assertFalse(areas.covers("የካ", "ቦሌ"))
        assertFalse(areas.covers("መላ አዲስ አበባ", "Adama"))
    }
}
