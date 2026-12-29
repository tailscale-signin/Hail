package com.aistra.hail.charging

import android.content.Context
import android.os.Build

internal data class ChargingConfig(val enabled: Boolean, val range: ChargingRange,
    val mode: ChargingMode, val boost: Boolean, val boot: Boolean, val startWithinRange: Boolean = false)
internal data class ChargingGrant(val endpoint: ChargingEndpoint, val fingerprint: String, val uid: Int,
    val validated: Boolean = !endpoint.experimental)
internal class ChargingStore(context: Context) {
    private val prefs = context.getSharedPreferences("hardware_battery_protection", Context.MODE_PRIVATE)
    fun config(): ChargingConfig {
        val lower = prefs.getInt("lower", 40).coerceIn(20, 90)
        val upper = prefs.getInt("upper", 60).coerceIn(lower + 5, 100)
        return ChargingConfig(prefs.getBoolean("enabled", false), ChargingRange(lower, upper),
            if (prefs.getBoolean("always", false)) ChargingMode.ALWAYS else ChargingMode.RANGE,
            prefs.getBoolean("boost", false), prefs.getBoolean("boot", true), prefs.getBoolean("startWithinRange", false))
    }
    fun save(value: ChargingConfig) = check(prefs.edit().putBoolean("enabled", value.enabled)
        .putInt("lower", value.range.lower).putInt("upper", value.range.upper)
        .putBoolean("always", value.mode == ChargingMode.ALWAYS).putBoolean("boost", value.boost)
        .putBoolean("boot", value.boot).putBoolean("startWithinRange", value.startWithinRange).commit()) { "Could not persist charging policy" }
    fun grant(): ChargingGrant? {
        val endpoint = prefs.getString("endpoint", null)?.let { name ->
            ChargingEndpoint.entries.firstOrNull { it.name == name }
        } ?: return null
        return ChargingGrant(endpoint, prefs.getString("fingerprint", "") ?: "", prefs.getInt("uid", -1),
            !endpoint.experimental || prefs.getBoolean("experimental_validated", false))
    }
    fun qualify(grant: ChargingGrant) {
        check(!pending()) { "Restore charging before changing backend" }
        check(prefs.edit().putString("endpoint", grant.endpoint.name)
            .putString("fingerprint", grant.fingerprint).putInt("uid", grant.uid)
            .putBoolean("experimental_validated", grant.endpoint.experimental && grant.validated).commit())
    }
    /** Requalification revokes stale authorization, but never discards pending restoration. */
    fun beginQualification() {
        check(!config().enabled && !pending()) { "Stop automation and restore charging first" }
        check(prefs.edit().remove("endpoint").remove("fingerprint").remove("uid").remove("experimental_validated").commit()) {
            "Could not revoke previous charging qualification"
        }
    }
    fun qualificationReport(): String = prefs.getString("qualification_report", null)
        ?: "No saved qualification report"
    fun saveQualificationReport(report: String) {
        check(prefs.edit().putString("qualification_report", report.take(32_000)).commit()) {
            "Could not persist qualification evidence"
        }
    }
    fun hold(): ChargingHold? = prefs.getString("session_hold", null)?.let { name ->
        ChargingHold.entries.firstOrNull { it.name == name }
    }
    fun hold(value: ChargingHold?) {
        if (hold() == value) return
        check(prefs.edit().putString("session_hold", value?.name).commit()) { "Could not persist charging pause" }
    }
    fun pending() = prefs.getBoolean("pending", false)
    // Must persist intent before sending a mutation; a crash cannot silently forget ownership.
    fun pending(value: Boolean) = check(prefs.edit().putBoolean("pending", value).commit())
    fun matches(grant: ChargingGrant, identity: AsusChargingBackend.Identity) =
        grant.fingerprint == Build.FINGERPRINT && grant.fingerprint == identity.fingerprint && grant.uid == identity.uid &&
            (!grant.endpoint.experimental || AsusGlobalModeProfile.supports(identity.fingerprint))
}
