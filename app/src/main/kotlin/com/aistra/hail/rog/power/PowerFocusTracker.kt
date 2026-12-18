package com.aistra.hail.rog.power

/** Tracks event order without waiting for privileged power operations. */
internal class PowerFocusTracker {
    data class Snapshot(val key: String?, val revision: Long, val epoch: Long)
    private var state = Snapshot(null, 0, 0)

    @Synchronized fun snapshot(): Snapshot = state

    @Synchronized fun update(key: String?) {
        // Even a repeated event invalidates a probe started before that event.
        state = Snapshot(key, state.revision + 1, state.epoch + if (key != state.key) 1 else 0)
    }

    @Synchronized fun updateIfCurrent(revision: Long, key: String?): Boolean {
        if (state.revision != revision) return false
        if (state.key != key) state = Snapshot(key, state.revision + 1, state.epoch + 1)
        return true
    }
}
