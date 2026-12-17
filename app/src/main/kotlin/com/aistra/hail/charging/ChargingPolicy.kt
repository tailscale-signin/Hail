package com.aistra.hail.charging

/** Pure policy: the controller never takes ownership of an externally enabled bypass. */
internal enum class ChargingMode { RANGE, ALWAYS }
internal enum class ChargingAction { HOLD, ENABLE, RELEASE }
internal data class ChargingRange(val lower: Int = 40, val upper: Int = 60) {
    init { require(lower in 20..90 && upper in 25..100 && upper - lower >= 5) }
}
internal object ChargingPolicy {
    fun decide(enabled: Boolean, wired: Boolean, level: Int?, range: ChargingRange,
               mode: ChargingMode, boost: Boolean, owns: Boolean, healthy: Boolean,
               startWithinRange: Boolean = false): ChargingAction {
        if (!enabled || !wired || level == null || level !in 0..100 || !healthy || boost)
            return if (owns) ChargingAction.RELEASE else ChargingAction.HOLD
        if (level <= range.lower) return if (owns) ChargingAction.RELEASE else ChargingAction.HOLD
        if (mode == ChargingMode.ALWAYS || startWithinRange || level >= range.upper)
            return if (owns) ChargingAction.HOLD else ChargingAction.ENABLE
        return ChargingAction.HOLD
    }
}

internal enum class ChargingEndpoint { ASUS_SYSFS, PASS_THROUGH }
internal data class ChargingObservation(val sysfs: Int?, val writable: Boolean, val setting: Int?,
    val exists: Boolean = sysfs != null, val readable: Boolean = sysfs != null,
    val rawNode: String? = sysfs?.toString(), val rawSetting: String? = setting?.toString()) {
    fun summary(): String {
        val nodeState = when {
            !exists && !readable -> "absent or hidden by permissions"
            !readable -> "read denied"
            sysfs == null -> "unsupported value"
            !writable -> "read-only"
            else -> "read/write candidate"
        }
        val settingState = when {
            setting != null -> "binary candidate; write permission not yet proven"
            rawSetting == "null" -> "absent"
            else -> "unavailable or unsupported value"
        }
        return "ASUS sysfs: $nodeState; raw=${rawNode ?: "unknown"}; writable=$writable\n" +
            "system pass_through: $settingState; raw=${rawSetting ?: "unknown"}"
    }
    fun value(endpoint: ChargingEndpoint) = when (endpoint) {
        ChargingEndpoint.ASUS_SYSFS -> sysfs
        ChargingEndpoint.PASS_THROUGH -> setting
    }
}
internal object ChargingQualification {
    /** Three observations made after explicit native UI transitions. No discovery writes. */
    fun candidates(normal: ChargingObservation, bypass: ChargingObservation,
                   restored: ChargingObservation): List<ChargingEndpoint> =
        ChargingEndpoint.entries.filter { endpoint ->
            normal.value(endpoint) == 0 && bypass.value(endpoint) == 1 &&
                restored.value(endpoint) == 0 &&
                (endpoint != ChargingEndpoint.ASUS_SYSFS ||
                    normal.writable && bypass.writable && restored.writable)
        }
}

/** Read-only observations: rank reversible changes, never use them as write authorization. */
internal object ChargingDifferential {
    fun reversibleChanges(off: Map<String, String>, on: Map<String, String>, restored: Map<String, String>): List<String> =
        off.keys.sorted().mapNotNull { key ->
            val a = off[key] ?: return@mapNotNull null
            val b = on[key] ?: return@mapNotNull null
            val c = restored[key] ?: return@mapNotNull null
            if (a != b && a == c) "$key: $a -> $b -> $c" else null
        }
}
