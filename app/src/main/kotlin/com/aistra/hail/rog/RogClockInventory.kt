package com.aistra.hail.rog

/** Parses the bounded, read-only inventory emitted by RogClockDiscovery. */
internal object RogClockInventory {
    data class Domain(
        val name: String,
        val minMhz: Long?,
        val maxMhz: Long?,
        val currentMhz: Long?,
        val governor: String?,
        val availableMhz: List<Long>,
        val governors: List<String>,
        val writable: Boolean
    )

    fun parse(report: String): List<Domain> {
        val result = mutableListOf<Domain>()
        var name: String? = null
        var divisor = 1L
        var writable = false
        val fields = mutableMapOf<String, String>()
        fun finish() {
            val label = name ?: return
            fun frequency(key: String): Long? = fields[key]?.toLongOrNull()
                ?.takeIf { it > 0 }?.div(divisor)?.takeIf { it in 1..10_000 }
            fun frequencies(key: String): List<Long> = RogClockDiscovery.mhz(fields[key].orEmpty(), divisor)
            val cpu = label.startsWith("CPU ")
            result += Domain(label, frequency(if (cpu) "cpuinfo_min_freq" else "devfreq/min_freq"),
                frequency(if (cpu) "cpuinfo_max_freq" else "devfreq/max_freq")
                    ?: frequency("max_gpuclk"),
                frequency(if (cpu) "scaling_cur_freq" else "gpuclk")
                    ?: frequency("devfreq/cur_freq"),
                fields[if (cpu) "scaling_governor" else "devfreq/governor"],
                frequencies(if (cpu) "scaling_available_frequencies" else "gpu_available_frequencies")
                    .ifEmpty { frequencies("devfreq/available_frequencies") },
                fields["scaling_available_governors"].orEmpty().split(Regex("\\s+")).filter { it.isNotBlank() },
                writable)
        }
        report.lineSequence().map { it.trim() }.forEach { line ->
            when {
                line.matches(Regex("CPU policy[0-9]+ \\(kHz\\)")) || line == "GPU (Hz)" -> {
                    finish()
                    fields.clear()
                    writable = false
                    name = line.substringBefore(" (")
                    divisor = if (line.startsWith("CPU ")) 1000 else 1_000_000
                }
                name != null && line == "max-frequency file: shell-writable (not qualified)" -> writable = true
                name != null && '=' in line -> {
                    val pair = line.split('=', limit = 2)
                    fields[pair[0]] = pair[1].trim()
                }
            }
        }
        finish()
        return result
    }
}
