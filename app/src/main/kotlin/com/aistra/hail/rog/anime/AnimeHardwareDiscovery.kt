package com.aistra.hail.rog.anime

import android.os.Build
import com.aistra.hail.rog.RogDevice
import com.aistra.hail.utils.ShizukuCommandClient
import com.aistra.hail.utils.ShizukuConnection
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/** Candidate enumeration only. Never invokes Binder transactions, writes sysfs, or changes SELinux. */
internal object AnimeHardwareDiscovery {
    data class Identity(val firmware: String, val uid: Int, val generation: Long)
    data class Section(val name: String, val outcome: String, val candidates: List<String>)
    data class Report(val identity: Identity, val sections: List<Section>) {
        fun text() = buildString {
            appendLine("Hail AniMe Vision hardware discovery")
            appendLine("Firmware: ${identity.firmware}")
            appendLine("Shizuku UID: ${identity.uid}")
            appendLine("Read-only observations; no driver qualified")
            sections.forEach { section ->
                appendLine("${section.name}: ${section.outcome}")
                section.candidates.forEach { appendLine(it) }
            }
        }
    }

    private data class Probe(val name: String, val command: String)
    // Fixed commands. Never interpolate user data into a shell invocation.
    private val probes = listOf(
        Probe("Android Binder services", "service list"),
        Probe("Vendor HAL services", "lshal"),
        Probe("LED class nodes", "ls -1 /sys/class/leds"),
        Probe("ASUS driver nodes", "ls -1 /sys/class/asuslib"),
        Probe("System packages", "pm list packages -s"),
        Probe("SELinux mode", "getenforce"),
        Probe("ASUS driver metadata", "ls -l /sys/class/asuslib"),
        Probe("LED class metadata", "ls -l /sys/class/leds"),
        Probe("Vendor device node names", "ls -1 /dev"),
        Probe("ASUS vendor service declarations", "ls -1 /vendor/etc/vintf/manifest")
    )
    private val relevant = Regex("asus|anime|aura|matrix|dot.?matrix|led|light|rog|gamecenter|armoury|aw22|is31|lp55|aura|asustek", RegexOption.IGNORE_CASE)

    internal fun candidates(name: String, output: String): List<String> =
        output.lineSequence().map { it.trim() }.filter { line ->
            line.isNotBlank() && line.length <= 240 &&
                (when (name) {
                    "SELinux mode" -> line in listOf("Enforcing", "Permissive", "Disabled")
                    "LED class nodes", "ASUS driver nodes", "LED class metadata", "ASUS driver metadata" -> !line.startsWith("total ")
                    else -> relevant.containsMatchIn(line)
                }) &&
                !line.contains("permission denied", true) && !line.contains("not found", true) &&
                !line.startsWith("ls:") && !line.startsWith("error", true) &&
                !line.contains("Exception")
        }.distinct().take(80).toList()

    private fun identity(): Identity? {
        if (!RogDevice.isAsus) return null
        val state = ShizukuConnection.state.value
        val uid = state.uid ?: return null
        if (!state.ready || uid !in listOf(0, 2000)) return null
        return Identity(Build.FINGERPRINT, uid, state.generation)
    }

    suspend fun scan(progress: (Int, Int) -> Unit = { _, _ -> }): Report {
        val expected = requireNotNull(identity()) { "Authorized ASUS Shizuku required" }
        val sections = mutableListOf<Section>()
        for ((index, probe) in probes.withIndex()) {
            currentCoroutineContext().ensureActive()
            check(identity() == expected) { "Shizuku connection changed; scan discarded" }
            val result = ShizukuCommandClient.execute(listOf("/system/bin/sh", "-c", probe.command), 4_000)
            check(identity() == expected) { "Shizuku connection changed; scan discarded" }
            val complete = result.exitCode == 0 && !result.timedOut && !result.truncated
            val lines = if (complete) candidates(probe.name, result.output) else emptyList()
            sections += Section(probe.name, when {
                result.timedOut -> "Timed out"
                result.truncated -> "Incomplete output"
                result.exitCode != 0 -> "Unavailable or access denied"
                lines.isEmpty() -> "No matching candidates observed"
                else -> "Read-only evidence observed (not qualified)"
            }, lines)
            progress(index + 1, probes.size)
        }
        return Report(expected, sections)
    }

    internal fun currentIdentity(): Identity? = identity()
}
