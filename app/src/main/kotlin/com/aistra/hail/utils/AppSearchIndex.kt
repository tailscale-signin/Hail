package com.aistra.hail.utils

import java.util.Locale

/** Immutable search inputs belong to package metadata, not to each keystroke. */
class AppSearchIndex(private val packageName: String, private val label: String) {
    private val foldedPackage = fold(packageName)
    private val foldedLabel = fold(label)
    private val upperPackage = packageName.uppercase()
    private val upperLabel = label.uppercase()
    private val nineKeyPackage by lazy { NineKeySearch.toNineKey(packageName) }
    private val nineKeyLabel by lazy { NineKeySearch.toNineKey(label) }
    private val pronunciations by lazy { PinyinSearch.pronunciations(label) }

    fun matches(query: Query): Boolean {
        if (query.text.isEmpty()) return true
        if (foldedPackage.contains(query.folded) || foldedLabel.contains(query.folded)) return true
        if (query.fuzzy && (FuzzySearch.containsInOrder(upperPackage, query.upper) ||
                FuzzySearch.containsInOrder(upperLabel, query.upper))) return true
        if (query.nineKey && (query.matchesDigits(nineKeyPackage) || query.matchesDigits(nineKeyLabel))) return true
        return query.pinyin?.matches(pronunciations) == true
    }

    class Query(val text: String, val fuzzy: Boolean, val nineKey: Boolean,
                locale: Locale = Locale.getDefault()) {
        internal val folded = fold(text)
        internal val upper = text.uppercase()
        internal val pinyin = if (locale.language == Locale.CHINESE.language && text.length in 1..48)
            PinyinSearch.CompiledQuery(text) else null

        internal fun matchesDigits(value: String) = value.contains(text, ignoreCase = true) ||
            fuzzy && FuzzySearch.containsInOrder(value.uppercase(), upper)
    }

    companion object {
        // Use the same character folding as Kotlin's ignoreCase comparison (including final sigma).
        private fun fold(value: String) = buildString(value.length) {
            value.forEach { append(it.uppercaseChar().lowercaseChar()) }
        }
    }
}
