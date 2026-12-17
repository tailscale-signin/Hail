package com.aistra.hail.rog.anime

import com.aistra.hail.utils.ShizukuCommandClient

/**
 * Compare only numeric, rear-display-related settings. No full settings dump
 * leaves the privileged worker, and a correlated value is never a write grant.
 */
internal object AnimeNativeState {
    private val key = Regex("(system|secure|global):[A-Za-z0-9_.-]{1,100}")
    private val relevant = Regex("anime|aura|matrix|rog.?vision|back.?led|rear.?led|dot.?led", RegexOption.IGNORE_CASE)
    private val numeric = Regex("[-+]?[0-9]{1,12}(\\.[0-9]{1,6})?")
    data class Capture(val identity: AnimeHardwareDiscovery.Identity, val values: Map<String, String>)
    data class Change(val key: String, val original: String, val changed: String)

    fun parse(text: String): Map<String, String> {
        val observed = linkedMapOf<String, String>()
        val duplicates = mutableSetOf<String>()
        text.lineSequence().forEach { line ->
            val parts = line.split('=', limit = 2)
            if (parts.size != 2 || !key.matches(parts[0]) || !relevant.containsMatchIn(parts[0]) ||
                !numeric.matches(parts[1])) return@forEach
            if (parts[0] in observed) duplicates += parts[0]
            observed[parts[0]] = parts[1]
        }
        duplicates.forEach { observed.remove(it) }
        return observed.entries.sortedBy { it.key }.take(128).associate { it.key to it.value }
    }

    fun compare(a: Capture, b: Capture, c: Capture): List<Change> {
        if (a.identity != b.identity || a.identity != c.identity) return emptyList()
        return a.values.mapNotNull { (name, original) ->
            val changed = b.values[name]
            if (changed != null && changed != original && c.values[name] == original)
                Change(name, original, changed) else null
        }.sortedBy { it.key }
    }

    // awk filters in the privileged process. No user text becomes a shell command.
    private val script = """
        for ns in system secure global; do
          data=${'$'}(settings --user current list "${'$'}ns" 2>/dev/null) || exit 1
          printf '%s\n' "${'$'}data" | awk -v ns="${'$'}ns" -F= '
            NF == 2 && tolower(${'$'}1) ~ /anime|aura|matrix|rog.?vision|back.?led|rear.?led|dot.?led/ &&
            ${'$'}1 ~ /^[A-Za-z0-9_.-]+$/ && length(${'$'}1) <= 100 &&
            ${'$'}2 ~ /^[-+]?[0-9]+([.][0-9]+)?$/ && length(${'$'}2) <= 20 {print ns ":" ${'$'}1 "=" ${'$'}2}
          ' || exit 1
        done
    """.trimIndent()

    suspend fun capture(): Capture {
        val expected = requireNotNull(AnimeHardwareDiscovery.currentIdentity()) { "Authorized ASUS Shizuku required" }
        val result = ShizukuCommandClient.execute(listOf("/system/bin/sh", "-c", script), 5_000)
        check(AnimeHardwareDiscovery.currentIdentity() == expected) { "Connection changed; capture discarded" }
        check(result.exitCode == 0 && !result.timedOut && !result.truncated) { "Native settings observation incomplete" }
        return Capture(expected, parse(result.output))
    }
}
