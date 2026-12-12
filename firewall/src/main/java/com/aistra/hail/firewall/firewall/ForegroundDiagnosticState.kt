package com.aistra.hail.firewall.firewall

/** Subscription health and fallback evidence are separate; a quiet observer has no heartbeat. */
internal object ForegroundDiagnosticState {
    fun age(sampleAt: Long, now: Long): Long? = sampleAt.takeIf { it >= 0 && it <= now }?.let { now - it }

    fun status(active: Boolean, observationOnly: Boolean, subscriptionStale: Boolean,
        fallbackAt: Long, fallbackAvailable: Boolean, now: Long): String = when {
        active && observationOnly -> if (subscriptionStale) "EVENT_OBSERVER_IDLE" else "EVENT_OBSERVER_ACTIVE"
        active && !subscriptionStale -> "SUBSCRIPTION_CURRENT"
        fallbackAvailable && age(fallbackAt, now)?.let { it < ForegroundMonitorPolicy.WATCHDOG_MS } == true -> "FALLBACK_CURRENT"
        active -> "FOREGROUND_EVIDENCE_STALE"
        else -> "INACTIVE"
    }
}
