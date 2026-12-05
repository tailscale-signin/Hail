package com.aistra.hail.firewall.firewall

/** Deadlines use elapsed realtime; the watchdog remains comfortably inside a ten-second lease. */
internal object ForegroundMonitorPolicy {
    const val WATCHDOG_MS = 5_000L
    const val RECOVERY_MS = 30_000L

    fun needsProbe(watcherActive: Boolean, lastSampleAt: Long, now: Long): Boolean =
        !watcherActive || lastSampleAt < 0 || now < lastSampleAt || now - lastSampleAt >= WATCHDOG_MS

    fun needsFocusUpdate(focused: Boolean, previous: Boolean?, samePolicy: Boolean, lastAppliedAt: Long, now: Long): Boolean =
        focused != previous || !samePolicy || lastAppliedAt < 0 || now < lastAppliedAt ||
            now - lastAppliedAt >= if (focused) 2_000L else RECOVERY_MS

    fun nextDelay(lastSampleAt: Long, lastRecoveryAt: Long, now: Long): Long {
        fun remaining(since: Long, interval: Long): Long =
            if (since < 0 || now < since) interval else (interval - (now - since)).coerceIn(1L, interval)
        return minOf(remaining(lastSampleAt, WATCHDOG_MS), remaining(lastRecoveryAt, RECOVERY_MS))
    }
}
