package com.aistra.hail.firewall.trackers

/** Only the currently installed APK can consume an install/update event. Catalog changes are separate. */
internal object TrackerObservationPolicy {
    data class Decision(val newOrUpdated: Boolean)

    fun decide(scanned: String, installed: String?, previous: String?, updatedAt: Long, enabledSince: Long): Decision? {
        if (scanned.isBlank() || installed != scanned) return null
        val changedAfterOptIn = enabledSince != Long.MAX_VALUE &&
            (updatedAt >= enabledSince || (updatedAt <= 0 && previous != null))
        return Decision(previous != scanned && changedAfterOptIn)
    }
}
