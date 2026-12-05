package com.aistra.hail.utils

import org.junit.Assert.*
import org.junit.Test
import java.util.Locale

class AppSearchIndexTest {
    @Test fun indexedSearchPreservesCaseSubsequenceAndNineKeyChoices() {
        val index = AppSearchIndex("com.example.calendar", "CAL-22")
        fun matches(text: String, fuzzy: Boolean = false, numeric: Boolean = false) =
            index.matches(AppSearchIndex.Query(text, fuzzy, numeric, Locale.ENGLISH))
        assertTrue(matches("EXAMPLE"))
        assertTrue(matches("CAL-22"))
        assertTrue(matches("22522", numeric = true))
        assertFalse(matches("22522"))
        assertTrue(matches("CL2", fuzzy = true))
        assertFalse(matches("CL2"))
        assertFalse(matches("CC22", fuzzy = true))
        assertTrue(matches(""))
    }

    @Test fun compiledPinyinPreservesAlternativeSyllablesWithoutSplicingReadings() {
        val index = AppSearchIndex("example.app", "重行A")
        val queries = listOf("chong", "zhong", "hang", "xing", "nghang", "zxa", "hangxing", "zxz")
        for (text in queries) {
            val actual = index.matches(AppSearchIndex.Query(text, false, false, Locale.CHINESE))
            assertEquals(text, PinyinSearch.matchesPronunciation("重行A", text), actual)
        }
        assertFalse(index.matches(AppSearchIndex.Query("chong", false, false, Locale.ENGLISH)))
    }

    @Test fun caseFoldingMatchesIgnoreCaseForFinalSigmaAndTurkishI() {
        for (label in listOf("ΟΣ", "İstanbul", "ı")) {
            val index = AppSearchIndex("example.app", label)
            for (text in listOf("ος", "σ", "i", "I", "ı")) {
                assertEquals("$label / $text", label.contains(text, ignoreCase = true),
                    index.matches(AppSearchIndex.Query(text, false, false, Locale.ENGLISH)))
            }
        }
    }
}
