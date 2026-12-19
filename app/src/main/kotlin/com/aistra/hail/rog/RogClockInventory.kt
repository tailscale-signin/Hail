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
        val writable: Boolean,
        val affectedCpus: List<Int>,
        val scalingMinKhz: Long?,
        val scalingMaxKhz: Long?,
        val availableKhz: List<Long>,
        val hardwareMinKhz: Long?,
        val hardwareMaxKhz: Long?,
        val currentKhz: Long?
    )

    private fun positiveKhz(raw: String?): Long? =
        raw?.toLongOrNull()?.takeIf { it in 1..10_000_000 }

    /** Configured cap relative to the reported hardware ceiling, not CPU utilization. */
    fun capPercent(domain: Domain): Int? {
        val cap = domain.scalingMaxKhz ?: return null
        val ceiling = domain.hardwareMaxKhz ?: return null
        if (cap > ceiling || ceiling <= 0) return null
        return ((cap * 100 + ceiling / 2) / ceiling).toInt()
    }

    /** Preserve sub-MHz values reported by cpufreq without locale-dependent rounding. */
    fun formatKhz(khz: Long): String {
        val whole = khz / 1000
        val fraction = (khz % 1000).toString().padStart(3, '0').trimEnd('0')
        return if (fraction.isEmpty()) whole.toString() else "$whole.$fraction"
    }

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
                writable,
                if (cpu) fields["affected_cpus"].orEmpty().split(Regex("\\s+"))
                    .mapNotNull { it.toIntOrNull() }.filter { it in 0..4095 }.distinct() else emptyList(),
                if (cpu) positiveKhz(fields["scaling_min_freq"]) else null,
                if (cpu) positiveKhz(fields["scaling_max_freq"]) else null,
                if (cpu) fields["scaling_available_frequencies"].orEmpty().split(Regex("\\s+"))
                    .mapNotNull { positiveKhz(it) }.distinct().sorted() else emptyList(),
                if (cpu) positiveKhz(fields["cpuinfo_min_freq"]) else null,
                if (cpu) positiveKhz(fields["cpuinfo_max_freq"]) else null,
                if (cpu) positiveKhz(fields["scaling_cur_freq"]) else null)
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

