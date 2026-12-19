package com.aistra.hail.rog

import com.aistra.hail.utils.ShizukuCommandClient
import com.aistra.hail.utils.ShizukuConnection

/** Frequencies are normalized only from interfaces with known units. */
internal object RogTelemetry {
    data class Clocks(val cpuMhz: Long?, val gpuMhz: Long?)

    fun parse(output: String): Clocks {
        val cpu = mutableMapOf<String, Long>()
        val gpu = mutableListOf<Long>()
        output.lineSequence().forEach { line ->
            val parts = line.trim().split('=', limit = 2)
            if (parts.size != 2) return@forEach
            val value = parts[1].trim().toLongOrNull() ?: return@forEach
            when {
                parts[0].matches(Regex("cpu:policy[0-9]+")) && value in 1_000..10_000_000 ->
                    cpu[parts[0]] = value / 1000
                parts[0] == "gpu:kgsl_hz" && value in 1_000_000..10_000_000_000L ->
                    gpu.add(value / 1_000_000)
            }
        }
        return Clocks(cpu.values.maxOrNull(), gpu.firstOrNull())
    }

    suspend fun read(): Clocks? {
        val session = ShizukuConnection.state.value
        if (!RogDevice.isAsus || !session.ready || session.uid !in listOf(0, 2000)) return null
        val script = """
            for d in /sys/devices/system/cpu/cpufreq/policy[0-9]*; do
                [ -r "${'$'}d/scaling_cur_freq" ] || continue
                v=; IFS= read -r v < "${'$'}d/scaling_cur_freq"
                printf 'cpu:%s=%s\n' "${'$'}{d##*/}" "${'$'}v"
            done
            d=/sys/class/kgsl/kgsl-3d0/gpuclk
            if [ -r "${'$'}d" ]; then
                v=; IFS= read -r v < "${'$'}d"
                printf 'gpu:kgsl_hz=%s\n' "${'$'}v"
            fi
            true
        """.trimIndent()
        val result = ShizukuCommandClient.execute(listOf("/system/bin/sh", "-c", script), 3_000)
        val current = ShizukuConnection.state.value
        if (!current.ready || current.uid != session.uid || current.generation != session.generation ||
            result.exitCode != 0 || result.timedOut || result.truncated) return null
        return parse(result.output)
    }
}
