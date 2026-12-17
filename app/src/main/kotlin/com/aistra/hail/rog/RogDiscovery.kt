package com.aistra.hail.rog

import android.os.Build
import com.aistra.hail.utils.ShizukuCommandClient
import com.aistra.hail.utils.ShizukuConnection

/** Read-only discovery. Only fixed numeric observations; no arbitrary shell input or settings dump. */
internal object RogDiscovery {
    internal val settings = listOf(
        "system:pass_through", "system:peak_refresh_rate", "system:min_refresh_rate",
        "global:low_power", "system:x_mode", "system:xmode"
    )
    private val nodes = mapOf(
        "node:bypass_stop_charging" to "/sys/class/asuslib/bypass_stop_charging",
        "node:charge_limit" to "/sys/class/power_supply/battery/charge_control_end_threshold",
        "node:gpu_clock" to "/sys/class/kgsl/kgsl-3d0/gpuclk"
    )
    internal val keys = settings + nodes.keys
    private val numeric = Regex("[-+]?[0-9]{1,14}(\\.[0-9]{1,6})?")

    data class Identity(val fingerprint: String, val uid: Int, val generation: Long)
    data class Snapshot(val identity: Identity, val values: Map<String, String>)
    data class Transition(val key: String, val normal: String, val changed: String)

    fun parse(output: String): Map<String, String> {
        val observed = linkedMapOf<String, String>()
        val duplicate = mutableSetOf<String>()
        output.lineSequence().forEach { line ->
            val pair = line.split('=', limit = 2)
            if (pair.size != 2 || pair[0] !in keys) return@forEach
            if (pair[0] in observed) duplicate.add(pair[0])
            val value = pair[1].trim()
            observed[pair[0]] = value.takeIf { numeric.matches(it) } ?: "unavailable"
        }
        return keys.associateWith { if (it in duplicate) "unavailable" else observed[it] ?: "unavailable" }
    }

    /** A/B/A rejects transient, missing or cross-connection observations. Still only correlation. */
    fun transitions(a: Snapshot, b: Snapshot, restored: Snapshot): List<Transition> {
        if (a.identity != b.identity || a.identity != restored.identity) return emptyList()
        return keys.mapNotNull { key ->
            // Dynamic telemetry is not a stable control value.
            if (key == "node:gpu_clock") return@mapNotNull null
            val first = a.values[key] ?: return@mapNotNull null
            val changed = b.values[key] ?: return@mapNotNull null
            if (numeric.matches(first) && numeric.matches(changed) &&
                first == restored.values[key] && first != changed) Transition(key, first, changed)
            else null
        }
    }

    private fun identity(): Identity? {
        if (!RogDevice.isAsus) return null
        val state = ShizukuConnection.state.value
        val uid = state.uid ?: return null
        if (!state.ready || uid !in listOf(0, 2000)) return null
        return Identity(Build.FINGERPRINT, uid, state.generation)
    }

    suspend fun capture(): Snapshot {
        val identity = requireNotNull(identity()) { "Authorized ASUS Shizuku connection required" }
        val script = buildString {
            settings.forEach { key ->
                val (namespace, name) = key.split(':', limit = 2)
                appendLine("v=\$(settings --user current get $namespace $name 2>/dev/null) || v=unavailable")
                appendLine("printf '%s=%s\\n' '$key' \"\$v\"")
            }
            nodes.forEach { (key, path) ->
                appendLine("v=\$(cat $path 2>/dev/null) || v=unavailable")
                appendLine("printf '%s=%s\\n' '$key' \"\$v\"")
            }
        }
        val result = ShizukuCommandClient.execute(listOf("/system/bin/sh", "-c", script), 5_000)
        check(identity == identity()) { "Shizuku identity changed; restart capture" }
        check(result.exitCode == 0 && !result.timedOut && !result.truncated) { "Discovery result unavailable or incomplete" }
        return Snapshot(identity, parse(result.output))
    }
}
