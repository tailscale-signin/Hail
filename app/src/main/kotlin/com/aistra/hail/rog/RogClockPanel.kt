package com.aistra.hail.rog

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.os.Build
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import com.aistra.hail.utils.ShizukuCommandClient
import com.aistra.hail.utils.ShizukuConnection
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

/** A writable file alone does not establish safe or supported clock control. */
internal object RogClockDiscovery {
    internal fun mhz(raw: String, divisor: Long): List<Long> {
        if (divisor <= 0) return emptyList()
        return raw.trim().split(Regex("\\s+")).mapNotNull { it.toLongOrNull() }
            .filter { it > 0 }.map { it / divisor }.filter { it in 1..10_000 }.distinct().sorted()
    }

    suspend fun scan(): String {
        val id = ShizukuConnection.state.value
        check(RogPowerControls.available && id.ready) { "Authorized ASUS Shizuku required" }
        val script = """
            for d in /sys/devices/system/cpu/cpufreq/policy[0-9]*; do
                [ -d "${'$'}d" ] || continue
                printf '\nCPU %s (kHz)\n' "${'$'}{d##*/}"
                for k in affected_cpus cpuinfo_min_freq cpuinfo_max_freq scaling_cur_freq scaling_min_freq scaling_max_freq scaling_available_frequencies scaling_available_governors scaling_governor; do
                    if [ -r "${'$'}d/${'$'}k" ]; then printf '%s=' "${'$'}k"; head -c 256 "${'$'}d/${'$'}k"; printf '\n'; fi
                done
                if [ -w "${'$'}d/scaling_max_freq" ]; then printf 'max-frequency file: shell-writable (not qualified)\n'; else printf 'max-frequency file: restricted or absent\n'; fi
            done
            d=/sys/class/kgsl/kgsl-3d0
            printf '\nGPU (Hz)\n'
            for k in gpuclk max_gpuclk gpu_available_frequencies devfreq/cur_freq devfreq/min_freq devfreq/max_freq devfreq/available_frequencies devfreq/governor; do
                if [ -r "${'$'}d/${'$'}k" ]; then printf '%s=' "${'$'}k"; head -c 256 "${'$'}d/${'$'}k"; printf '\n'; fi
            done
            if [ -w "${'$'}d/devfreq/max_freq" ]; then printf 'max-frequency file: shell-writable (not qualified)\n'; else printf 'max-frequency file: restricted or absent\n'; fi
            true
        """.trimIndent()
        val result = ShizukuCommandClient.execute(listOf("/system/bin/sh", "-c", script), 5_000)
        val after = ShizukuConnection.state.value
        check(after.ready && after.uid == id.uid && after.generation == id.generation) { "Shizuku session changed; rescan" }
        check(result.exitCode == 0 && !result.truncated && !result.timedOut) { "Clock inventory unavailable" }
        return "Firmware: ${Build.FINGERPRINT}\nPrivilege: ${id.uid}\n" +
            result.output.take(10_000).trim() + "\nInventory only. No frequency, voltage, thermal or governor writes performed."
    }
}

@Composable
internal fun RogClockPanel(context: Context, openNative: () -> Unit) {
    val connection by ShizukuConnection.state.collectAsState()
    val scope = rememberCoroutineScope()
    var report by remember(connection.generation, connection.uid) { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    Text("CPU & GPU inventory", style = MaterialTheme.typography.titleMedium)
    Text("Read CPU policy clusters, affected CPUs, configured scaling limits, available frequencies and governors, and GPU devfreq limits. A reported writable file is not proof that changing it is safe.")
    OutlinedButton(enabled = !busy && connection.ready && RogPowerControls.available, onClick = {
        busy = true
        scope.launch {
            try { report = RogClockDiscovery.scan() }
            catch (cancelled: CancellationException) { throw cancelled }
            catch (error: Exception) { report = error.message ?: "Scan failed" }
            finally { busy = false }
        }
    }) { Text("Scan CPU & GPU tuning capabilities") }
    if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
    if (report.isNotEmpty()) {
        val domains = remember(report) { RogClockInventory.parse(report) }
        report.lineSequence().take(2).filter { it.startsWith("Firmware: ") || it.startsWith("Privilege: ") }
            .forEach { Text(it, style = MaterialTheme.typography.bodySmall) }
        domains.forEach { domain ->
            HorizontalDivider()
            Text(domain.name, style = MaterialTheme.typography.titleMedium, color = RogCyan)
            if (domain.affectedCpus.isNotEmpty()) {
                Text("Affected CPUs: " + domain.affectedCpus.joinToString(", "))
            }
            if (domain.name.startsWith("CPU ")) {
                fun formatLimit(value: Long?) = value?.let(RogClockInventory::formatKhz) ?: "Unknown"
                Text("Configured scaling limits: ${formatLimit(domain.scalingMinKhz)}–${formatLimit(domain.scalingMaxKhz)} MHz")
                RogClockInventory.capPercent(domain)?.let { percent ->
                    Text("Configured maximum: $percent% of reported hardware ceiling (not utilization)",
                        style = MaterialTheme.typography.bodySmall)
                }
            }
            if (domain.name == "GPU" && domain.currentMhz == null && domain.maxMhz == null && domain.minMhz == null) {
                Text("GPU clock telemetry unavailable through the current privilege; no frequency inferred.",
                    color = RogAmber, style = MaterialTheme.typography.bodySmall)
            }
            fun clock(khz: Long?, mhz: Long?) = khz?.let(RogClockInventory::formatKhz) ?: mhz?.toString() ?: "Unknown"
            Text("Reported limits: ${clock(domain.hardwareMinKhz, domain.minMhz)}–${clock(domain.hardwareMaxKhz, domain.maxMhz)} MHz")
            Text("Current: ${clock(domain.currentKhz, domain.currentMhz)} MHz · Governor: ${domain.governor ?: "Unknown"}")
            val clocks = if (domain.availableKhz.isNotEmpty())
                domain.availableKhz.map(RogClockInventory::formatKhz) else domain.availableMhz.map { it.toString() }
            Text(if (clocks.isEmpty()) "Available clocks: Unavailable"
                else "Available clocks: " + clocks.joinToString(", ") + " MHz",
                style = MaterialTheme.typography.bodySmall)
            if (domain.governors.isNotEmpty()) Text("Governors: " + domain.governors.joinToString(", "))
            Text(if (domain.writable) "Shell reports writable; control unqualified" else "Write access restricted or unknown",
                color = RogAmber, style = MaterialTheme.typography.bodySmall)
        }
        if (domains.isEmpty()) Text("No readable clock domains detected.")
        var showRaw by remember(report) { mutableStateOf(false) }
        TextButton(onClick = { showRaw = !showRaw }) { Text(if (showRaw) "Hide raw inventory" else "Show raw inventory") }
        if (showRaw) Text(report, style = MaterialTheme.typography.bodySmall)
        OutlinedButton(onClick = {
            context.getSystemService(ClipboardManager::class.java)?.setPrimaryClip(ClipData.newPlainText("ROG clock capabilities", report))
        }) { Text("Copy clock diagnostics") }
    }
    val reference = remember(context) {
        runCatching { context.assets.open("rog/ai2501-clock-inventory.txt").bufferedReader().use { it.readText() } }.getOrNull()
    }
    var showReference by remember { mutableStateOf(false) }
    if (reference != null) {
        Text("AI2501 clock inventory reference", style = MaterialTheme.typography.titleMedium)
        Text("Supplied capture for firmware 36.0810.1810.96. This is not a live reading.",
            style = MaterialTheme.typography.bodySmall)
        TextButton(onClick = { showReference = !showReference }) {
            Text(if (showReference) "Hide reference inventory" else "Show reference inventory")
        }
        if (showReference) {
            Text(reference, style = MaterialTheme.typography.bodySmall)
            OutlinedButton(onClick = {
                context.getSystemService(ClipboardManager::class.java)
                    ?.setPrimaryClip(ClipData.newPlainText("ROG clock inventory reference", reference))
            }) { Text("Copy reference inventory") }
        }
    }
    Text("Direct overclocking: locked until a documented or qualified firmware interface exists.", color = RogAmber)
    Button(onClick = openNative) { Text("Open ASUS native performance tuning") }
    Text("Use X Mode in System modes for the available OEM performance profile. No thermal protection, voltage or clock limits are bypassed.")
}


