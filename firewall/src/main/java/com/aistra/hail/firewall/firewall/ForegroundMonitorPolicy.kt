package com.aistra.hail.firewall.firewall

/** Deadlines use elapsed realtime; the watchdog remains comfortably inside a ten-second lease. */
internal object ForegroundMonitorPolicy {
    const val WATCHDOG_MS = 5_000L
    const val RECOVERY_MS = 30_000L
    const val FALLBACK_PROBE_MS = 1_000L
    const val WATCH_RESTART_BACKOFF_MS = 15_000L

    /** A dead subscription is retried independently of the bounded task-query fallback. */
    fun watchRestartDue(lastAttemptAt: Long, now: Long): Boolean =
        due(lastAttemptAt, now, WATCH_RESTART_BACKOFF_MS)

    fun taskProbeDue(watcherHealthy: Boolean, lastEvidenceAt: Long, now: Long): Boolean =
        due(lastEvidenceAt, now, if (watcherHealthy) WATCHDOG_MS else FALLBACK_PROBE_MS)

    private fun due(lastAt: Long, now: Long, interval: Long): Boolean =
        lastAt < 0 || now < lastAt || now - lastAt >= interval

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
