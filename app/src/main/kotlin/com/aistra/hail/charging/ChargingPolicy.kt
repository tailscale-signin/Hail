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

internal enum class ChargingEndpoint {
    ASUS_SYSFS, PASS_THROUGH, ASUS_GLOBAL_BYPASS_ZERO, ASUS_GLOBAL_BYPASS_ONE;
    val experimental get() = this == ASUS_GLOBAL_BYPASS_ZERO || this == ASUS_GLOBAL_BYPASS_ONE
    // All runtime ownership uses logical 0=normal / 1=bypass.
    fun raw(logical: Int): Int {
        require(logical in 0..1)
        return if (this == ASUS_GLOBAL_BYPASS_ZERO) 1 - logical else logical
    }
    fun logical(value: Int?): Int? = value?.takeIf { it in 0..1 }?.let { raw(it) }
}
internal object AsusGlobalModeProfile {
    const val FINGERPRINT = "asus/WWAI2501/ASUSAI2501:16/BQ2A.250525.001/36.0810.1810.96:user/release-keys"
    const val KEY = "asus_sys_charging_mode"
    fun supports(fingerprint: String) = fingerprint == FINGERPRINT
}
internal data class ChargingObservation(val sysfs: Int?, val writable: Boolean, val setting: Int?,
    val exists: Boolean = sysfs != null, val readable: Boolean = sysfs != null,
    val rawNode: String? = sysfs?.toString(), val rawSetting: String? = setting?.toString(),
    val globalMode: Int? = null, val rawGlobalMode: String? = globalMode?.toString(),
    val nodeListed: Boolean = exists) {
    fun summary(): String {
        val nodeState = when {
            nodeListed && !exists && !readable -> "listed but inaccessible"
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
            "system pass_through: $settingState; raw=${rawSetting ?: "unknown"}\n" +
            "global asus_sys_charging_mode: raw=${rawGlobalMode ?: "unknown"} (mode selector; electrical behavior unverified)"
    }
    fun value(endpoint: ChargingEndpoint) = when (endpoint) {
        ChargingEndpoint.ASUS_SYSFS -> sysfs
        ChargingEndpoint.PASS_THROUGH -> setting
        ChargingEndpoint.ASUS_GLOBAL_BYPASS_ZERO, ChargingEndpoint.ASUS_GLOBAL_BYPASS_ONE -> endpoint.logical(globalMode)
    }
}
internal object ChargingQualification {
    /** A pair is provisional only; the third capture is still required for authorization. */
    fun hasTransition(normal: ChargingObservation, bypass: ChargingObservation, allowAsusGlobal: Boolean): Boolean =
        candidates(normal, bypass, normal, allowAsusGlobal).isNotEmpty()

    /** Three observations made after explicit native UI transitions. No discovery writes. */
    fun candidates(normal: ChargingObservation, bypass: ChargingObservation,
                   restored: ChargingObservation, allowAsusGlobal: Boolean = false): List<ChargingEndpoint> =
        ChargingEndpoint.entries.filter { endpoint ->
            (!endpoint.experimental || allowAsusGlobal) &&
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
