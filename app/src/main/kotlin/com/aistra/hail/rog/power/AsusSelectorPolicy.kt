package com.aistra.hail.rog.power

import com.aistra.hail.rog.RogNativeMode

/** X Mode and unreadable game-mode state take priority over automation. */
internal object AsusSelectorPolicy {
    const val MAX_ATTEMPTS = 3

    /** Retry transient failures twice per policy generation; external changes remain respected. */
    class ActivationRetry {
        private var generation: Long? = null
        private var failures = 0
        private var retryAt = 0L
        fun blocked(current: Long, now: Long): Boolean =
            generation == current && (failures >= 2 || now < retryAt)
        fun failed(current: Long, now: Long, external: Boolean = false) {
            if (generation != current) failures = 0
            generation = current
            failures = if (external) 2 else failures + 1
            retryAt = now + 30_000L
        }
        /** Battery Saver just turned on, so one failed request may succeed now. Do not wait for the cooldown. */
        fun conditionsChanged(current: Long) { if (generation == current && failures < 2) retryAt = 0L }
        /** No further attempt is due until the app is reopened or the policy starts again. */
        fun exhausted(current: Long): Boolean = generation == current && failures >= 2
        fun reset() { generation = null; failures = 0; retryAt = 0 }
    }

    /**
     * A charger or Hail's own Battery Saver request can make ASUS move its selectors back a moment
     * later. Allow one new request per event, so a real manual change still wins.
     */
    class PowerSourceReversion(private val windowMs: Long = 20_000L) {
        // Set by a system broadcast, read by the power worker.
        @Volatile private var window: LongRange? = null
        fun changed(now: Long, forMs: Long = windowMs) { window = now..maxOf(now + forMs, window?.last ?: 0L) }
        fun available(now: Long): Boolean = window?.contains(now) == true
        fun consume() { window = null }
    }

    /** A transient match must not count as a completed transition. */
    class Confirmation(private val required: Int = 3) {
        init { require(required > 0) }
        private var consecutive = 0
        fun sample(matches: Boolean): Boolean {
            consecutive = if (matches) consecutive + 1 else 0
            return consecutive >= required
        }
    }

    fun shouldAcquire(active: Boolean, mode: RogNativeMode?, blocked: Boolean): Boolean =
        active && !blocked && mode == RogNativeMode.DYNAMIC

    /** Only a Dynamic baseline captured for this Android command can explain a late partial change. */
    fun changedByAndroid(baseline: Long?, session: Long, current: Selectors, immediate: Boolean): Boolean =
        baseline == session && current.permits(9, 11) &&
            (current.mode == null || immediate && current.mode == RogNativeMode.ULTRA_DURABLE)

    fun canResume(active: Boolean, owned: Boolean, current: Selectors, failed: Boolean,
                  freshAndroidRequest: Boolean = false): Boolean =
        active && owned && !failed && current.permits(9, 11) &&
            (current.mode == null || freshAndroidRequest)

    /** A continuous run of confirmed pairs may reuse verification, never a new session or a changed pair. */
    class UltraReadback {
        private var confirmedSession: Long? = null
        fun confirmed(session: Long) { confirmedSession = session }
        fun reset() { confirmedSession = null }
        fun stillConfirmed(session: Long, current: Selectors): Boolean {
            if (session != confirmedSession || current.mode != RogNativeMode.ULTRA_DURABLE) reset()
            return confirmedSession != null
        }
    }

    fun ownsUltra(leases: List<PowerLease>, keys: Set<String>, fingerprint: String, uid: Int?): Boolean =
        uid != null && leases.size == keys.size && leases.map { it.key }.toSet() == keys &&
            leases.all { it.original == "9" && it.requested == "11" && it.fingerprint == fingerprint && it.uid == uid }

    data class Selectors(val global: Int?, val system: Int?, val game: Int?) {
        val mode get() = com.aistra.hail.rog.RogNativeModeProfile.decode(global, system, game)
        val xModeSelected get() = game == 1 || global == 5 || system == 5
        val xModePossible get() = game != 0 || global == 5 || system == 5
        /** Another complete ASUS profile, such as Advanced. Its selection releases Hail's recovery record. */
        fun otherProfile(from: Int?, to: Int?): Boolean =
            !xModePossible && global != null && global == system && global != from && global != to
        fun permits(from: Int?, to: Int?): Boolean =
            !xModePossible && global in setOf(from, to) && system in setOf(from, to) &&
                global != null && system != null
    }
}
