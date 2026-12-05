package com.aistra.hail.utils

import net.sourceforge.pinyin4j.PinyinHelper
import java.util.Locale

object PinyinSearch {
    fun searchPinyinAll(raw: String?, query: String?): Boolean {
        if (query.isNullOrEmpty()) return true
        if (raw.isNullOrEmpty() || query.length > 48 || Locale.getDefault().language != Locale.CHINESE.language) return false
        return matchesPronunciation(raw, query)
    }

    internal fun matchesPronunciation(raw: String, query: String): Boolean =
        CompiledQuery(query).matches(pronunciations(raw))

    internal fun pronunciations(raw: String): List<List<String>> = raw.map { ch ->
        PinyinHelper.toHanyuPinyinStringArray(ch)?.map { it.dropLast(1) }?.distinct() ?: listOf(ch.toString())
    }

    internal class CompiledQuery(query: String) {
        private val length = query.length
        private val masks = mutableMapOf<Char, Long>()
        private val complete: Long

        init {
            require(query.length in 1..48)
            // Merge alternatives only at syllable boundaries; never splice two different readings.
            for ((index, ch) in query.withIndex()) {
                val key = ch.uppercaseChar().lowercaseChar()
                masks[key] = (masks[key] ?: 0L) or (1L shl index)
            }
            complete = 1L shl (query.length - 1)
        }

        private fun advance(state: Long, ch: Char) =
            ((state shl 1) or 1L) and (masks[ch.uppercaseChar().lowercaseChar()] ?: 0L)

        fun matches(pronunciations: List<List<String>>): Boolean {
            var spellings = 0L
            var initials = 0L
            for (readings in pronunciations) {
                var nextSpellings = 0L
                var nextInitials = 0L
                for (reading in readings) {
                    var state = spellings
                    for (ch in reading) {
                        state = advance(state, ch)
                        if ((state and complete) != 0L) return true
                    }
                    nextSpellings = nextSpellings or state
                    if (length <= 8) nextInitials = nextInitials or advance(initials, reading.first())
                }
                spellings = nextSpellings
                initials = nextInitials
                if ((initials and complete) != 0L) return true
            }
            return false
        }
    }
}
