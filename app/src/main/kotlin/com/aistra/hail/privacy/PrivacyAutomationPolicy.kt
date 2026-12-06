package com.aistra.hail.privacy

/** Operation state only: no inventory, launch timestamps or usage history. */
data class LockdownLedger(
    val requested: Boolean = false,
    val mode: String = "",
    val targets: Set<String> = emptySet(),
    val owned: Set<String> = emptySet(),
    val pending: Set<String> = emptySet(),
    val overrides: Set<String> = emptySet(),
    val identities: Map<String, String> = emptyMap()
) {
    fun enlist(packages: Set<String>) = copy(pending = pending + (packages intersect targets) - overrides)
    fun applied(confirmed: Set<String>) = copy(
        owned = owned + (confirmed intersect pending) - overrides,
        pending = pending - confirmed
    )
    fun relinquish(packages: Set<String>) = copy(owned = owned - packages, pending = pending - packages,
        overrides = overrides + (packages intersect targets))
    fun forget(packages: Set<String>) = copy(targets = targets - packages, owned = owned - packages,
        pending = pending - packages, overrides = overrides - packages, identities = identities - packages)
    fun released(packages: Set<String>) = copy(owned = owned - packages, pending = pending - packages)
    val freezeRecovery: Set<String> get() = (targets + owned + pending) - overrides
    val releaseRecovery: Set<String> get() = (owned + pending) - overrides
    /** A request queued before a manual change must recheck ownership under the mutation gate. */
    fun permitsFreeze(packages: Set<String>): Boolean =
        requested && packages.isNotEmpty() && freezeRecovery.containsAll(packages)
    fun permitsRelease(packages: Set<String>): Boolean =
        !requested && packages.isNotEmpty() && releaseRecovery.containsAll(packages)
}

/** An observed departure schedules one bounded refreeze; unknown/screen-off invalidates it. */
class RefreezePolicy {
    data class Ticket(val packageName: String, val generation: Long)
    private var foreground: String? = null
    private var generation = 0L
    private val departures = linkedMapOf<String, Long>()
    @Synchronized fun observe(next: String?, managed: Set<String>): Ticket? {
        if (next == foreground) return null
        val previous = foreground
        foreground = next
        generation++
        if (next == null) { departures.clear(); return null }
        departures.remove(next)
        return if (previous != null && previous in managed) {
            if (departures.size >= 512) departures.remove(departures.keys.first())
            departures[previous] = generation
            Ticket(previous, generation)
        } else null
    }
    @Synchronized fun current(ticket: Ticket, observed: String?): Boolean =
        departures[ticket.packageName] == ticket.generation && observed != null &&
            observed == foreground && observed != ticket.packageName
    @Synchronized fun cancel(packageName: String) { departures.remove(packageName) }
    @Synchronized fun reset() { foreground = null; generation++; departures.clear() }
}

object PrivacyAutomationPolicy {
    const val REFREEZE_ON_LEAVE = "privacy_refreeze_on_leave"
    const val REFREEZE_DELAY = "privacy_refreeze_delay_seconds"
    const val LOCKDOWN_ON_SCREEN_OFF = "privacy_lockdown_on_screen_off"
    const val MIN_DELAY_SECONDS = 1
    const val MAX_DELAY_SECONDS = 300
    fun boundedDelay(seconds: Int) = seconds.coerceIn(MIN_DELAY_SECONDS, MAX_DELAY_SECONDS)
    fun validatedDelay(value: Any?): Int {
        require(value is Number && value.toDouble().isFinite() && value.toDouble() == value.toInt().toDouble())
        return value.toInt().also { require(it in MIN_DELAY_SECONDS..MAX_DELAY_SECONDS) }
    }
    fun mayFreeze(selected: Boolean, whitelisted: Boolean, critical: Boolean, self: Boolean,
                  foreground: Boolean, activityInProgress: Boolean): Boolean =
        selected && !whitelisted && !critical && !self && !foreground && !activityInProgress
}

/** Retain the pre-lock task across screen-off listener teardown, never across a lost live observer. */
class ScreenOffForegroundEvidence {
    private var key: String? = null
    private var watcherGeneration = -1
    private var offUntil = -1L
    @Synchronized fun observe(next: String?, interactive: Boolean, now: Long, generation: Int) {
        if (next != null) {
            key = next; watcherGeneration = generation; offUntil = -1L
        } else if (interactive) {
            reset()
        } else if (key != null && watcherGeneration == generation && offUntil < 0L) {
            offUntil = now + 5_000L
        }
    }
    @Synchronized fun atScreenOff(interactive: Boolean, observerActive: Boolean, now: Long, generation: Int): String? =
        key?.takeIf { !interactive && watcherGeneration == generation &&
            (observerActive || offUntil >= 0L && now in 0..offUntil) }
    @Synchronized fun reset() { key = null; watcherGeneration = -1; offUntil = -1L }
}
