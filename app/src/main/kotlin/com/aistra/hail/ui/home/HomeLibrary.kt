package com.aistra.hail.ui.home

internal object HomeLibrary {
    private val packageName = Regex("[A-Za-z0-9_]+(?:[.][A-Za-z0-9_]+)*")

    // Validate the entire import before changing any managed app.
    fun packages(values: List<Any?>): List<String> = values.map {
        val name = (it as? String)?.trim()
        require(name != null && name.length <= 255 && packageName.matches(name))
        name
    }.distinct()

    fun freshTagId(name: String, used: Set<Int>): Int {
        var candidate = name.hashCode()
        while (candidate == 0 || candidate in used) candidate++
        return candidate
    }

    // Never target apps added or removed between list submission and display.
    fun matches(shown: List<String>, current: Set<String>, searching: Boolean) =
        (searching || shown.size == current.size) && shown.all { it in current }
}
