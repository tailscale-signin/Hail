package com.aistra.hail.firewall.utils

/** Only framed, allowlisted fields are copied from a privileged helper into an exported report. */
data class FirewallHelperDiagnostics(
    val available: Boolean = false,
    val sdk: Int? = null,
    val version: Int? = null,
    val retainedForRecovery: Boolean = false,
    val methods: Map<String, Boolean> = emptyMap(),
    val interval: Map<String, Long> = emptyMap()
) {
    internal fun appendTo(report: StringBuilder) = with(report) {
        appendLine("Helper diagnostics: ${if (available) "AVAILABLE" else "UNAVAILABLE"}")
        appendLine("Helper version: ${version ?: "UNKNOWN"}")
        appendLine("Helper retained for recovery: $retainedForRecovery")
        appendLine("Helper Android SDK: ${sdk ?: "UNKNOWN"}")
        appendLine("Readback methods discovered: ${methodNames.joinToString(", ") { name -> "$name=${methods[name]?.let { if (it) 1 else 0 } ?: "UNKNOWN"}" }}")
        // These are helper-wide deltas. Concurrent foreground leases may contribute to them.
        appendLine("Helper-wide interval counters: ${counterNames.joinToString(", ") { name -> "$name=${interval[name] ?: "UNKNOWN"}" }}")
    }

    companion object {
        private val methodNames = listOf("uidReadMethod", "uidWriteMethod", "chainReadMethod", "chainWriteMethod", "meteredWriteMethod", "boundedReadback")
        private val counterNames = listOf("reads", "snapshots", "writes", "retries", "verified", "unverified", "elapsedMs")
        private val field = Regex("(?:^|\\s)([A-Za-z]+)=([0-9]{1,18})(?=\\s|$)")

        fun from(before: Pair<String, String>, after: Pair<String, String>): FirewallHelperDiagnostics {
            val capabilities = parse(after.first, "OK HAIL-FIREWALL-CAPABILITIES 1 ")
                ?: parse(before.first, "OK HAIL-FIREWALL-CAPABILITIES 1 ")
            val helperIdentity = capabilities ?: parse(after.first, "UNKNOWN ") ?: parse(before.first, "UNKNOWN ")
            val oldCounters = parse(before.second, "OK HAIL-FIREWALL-METRICS 1 ")
            val newCounters = parse(after.second, "OK HAIL-FIREWALL-METRICS 1 ")
            val interval = if (oldCounters != null && newCounters != null &&
                oldCounters["instance"]?.takeIf { it > 0 } == newCounters["instance"] && newCounters["instance"] != null &&
                counterNames.all { oldCounters[it] != null && newCounters[it] != null && newCounters.getValue(it) >= oldCounters.getValue(it) })
                counterNames.associateWith { newCounters.getValue(it) - oldCounters.getValue(it) } else emptyMap()
            return FirewallHelperDiagnostics(
                available = capabilities != null,
                sdk = capabilities?.get("sdk")?.takeIf { it in 1L..999L }?.toInt(),
                version = helperIdentity?.get("helperVersion")?.takeIf { it in 1L..999_999L }?.toInt(),
                retainedForRecovery = helperIdentity?.get("retainedForRecovery") == 1L,
                methods = methodNames.mapNotNull { key -> capabilities?.get(key)?.takeIf { it in 0L..1L }?.let { key to (it == 1L) } }.toMap(),
                interval = interval
            )
        }

        private fun parse(value: String, prefix: String): Map<String, Long>? {
            if (!value.startsWith(prefix) || value.length > 4096) return null
            val pairs = field.findAll(value.substring(prefix.length)).mapNotNull { match ->
                match.groupValues[2].toLongOrNull()?.let { match.groupValues[1] to it }
            }.toList()
            if (pairs.map { it.first }.toSet().size != pairs.size) return null
            return pairs.toMap()
        }
    }
}

internal object FirewallVerificationDetails {
    private val stages = setOf("PREFLIGHT", "VERIFY", "CHAIN_VERIFY", "LEASE_RELEASE")
    private val field = Regex("(?:^|\\s)(stage|expected|observed|attempts|elapsedMs)=([A-Z_]+|[0-9]{1,12})(?=\\s|$)")

    fun sanitized(errors: Collection<String>): List<String> = errors.mapNotNull { error ->
        val fields = field.findAll(error).associate { it.groupValues[1] to it.groupValues[2] }
        val stage = fields["stage"]?.takeIf { it in stages } ?: return@mapNotNull null
        val expected = fields["expected"]?.takeIf { it in setOf("0", "1", "2") } ?: "UNKNOWN"
        val observed = fields["observed"]?.takeIf { it in setOf("0", "1", "2") } ?: "UNKNOWN"
        val attempts = fields["attempts"]?.toIntOrNull()?.takeIf { it in 1..100 }?.toString() ?: "UNKNOWN"
        val elapsed = fields["elapsedMs"]?.toLongOrNull()?.takeIf { it in 0..86_400_000L }?.toString() ?: "UNKNOWN"
        "stage=$stage expected=$expected observed=$observed attempts=$attempts elapsedMs=$elapsed"
    }.distinct().sorted().take(32)
}
