package com.aistra.hail.firewall.firewall

/** A late callback from an old subscription cannot change the new watcher's health. */
internal class ForegroundWatchHealth {
    data class State(val generation: Long = 0, val active: Boolean = false,
        val failed: Boolean = false, val startedAt: Long = -1, val sampleAt: Long = -1)

    @Volatile var state = State()
        private set
    private var owner: Any? = null

    @Synchronized fun begin(now: Long, owner: Any = this): Long {
        this.owner = owner
        state = State(generation = state.generation + 1, startedAt = now)
        return state.generation
    }

    @Synchronized fun connected(generation: Long, accepted: Boolean): Boolean {
        if (state.generation != generation || state.failed) return false
        state = state.copy(active = accepted, failed = !accepted)
        return accepted
    }

    @Synchronized fun sample(generation: Long, now: Long): Boolean {
        if (state.generation != generation || state.failed) return false
        state = state.copy(sampleAt = now)
        return true
    }

    @Synchronized fun failed(generation: Long): Boolean {
        if (state.generation != generation || state.failed) return false
        state = state.copy(active = false, failed = true)
        return true
    }

    /** A stopped service cannot tear down a replacement service's subscription. */
    @Synchronized fun stop(owner: Any? = null): Boolean {
        if (owner != null && this.owner !== owner) return false
        this.owner = null
        state = State(generation = state.generation + 1)
        return true
    }

    @Synchronized fun belongsTo(owner: Any): Boolean = this.owner === owner

    fun isCurrent(generation: Long): Boolean = state.generation == generation && !state.failed

    fun stale(now: Long): Boolean {
        val snapshot = state
        val evidence = snapshot.sampleAt.takeIf { it >= 0 } ?: snapshot.startedAt
        return snapshot.active && (evidence < 0 || now < evidence ||
            now - evidence >= ForegroundMonitorPolicy.WATCHDOG_MS)
    }
}
