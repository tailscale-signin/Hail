package com.aistra.hail.rog.power

/** Tracks event order without waiting for privileged power operations. */
internal class PowerFocusTracker {
    data class Snapshot(val key: String?, val revision: Long, val epoch: Long)
    private var state = Snapshot(null, 0, 0)
    private var misses = 0

    @Synchronized fun snapshot(): Snapshot = state

    /** The shared observer reports both stream failures and empty tasks as a blank event. */
    @Synchronized fun invalidateProbe() {
        state = state.copy(revision = state.revision + 1)
    }

    @Synchronized fun update(key: String?) {
        misses = 0
        // Even a repeated event invalidates a probe started before that event.
        state = Snapshot(key, state.revision + 1, state.epoch + if (key != state.key) 1 else 0)
    }

    @Synchronized fun updateIfCurrent(revision: Long, key: String?): Boolean {
        if (state.revision != revision) return false
        misses = 0
        if (state.key != key) update(key)
        return true
    }

    /** A busy helper is not evidence of an exit. Release on sustained loss of evidence. */
    @Synchronized fun unavailable(revision: Long): Boolean {
        if (state.revision != revision || state.key == null) return false
        if (++misses < 3) return false
        update(null)
        return true
    }
}
