package com.aistra.hail.rog.power

/** X Mode and unreadable game-mode state take priority over automation. */
internal object AsusSelectorPolicy {
    const val MAX_ATTEMPTS = 3

    /** A transient match must not count as a completed transition. */
    class Confirmation(private val required: Int = 3) {
        init { require(required > 0) }
        private var consecutive = 0
        fun sample(matches: Boolean): Boolean {
            consecutive = if (matches) consecutive + 1 else 0
            return consecutive >= required
        }
    }

    fun shouldAcquire(active: Boolean, mode: com.aistra.hail.rog.RogNativeMode?, blocked: Boolean): Boolean =
        active && !blocked && mode == com.aistra.hail.rog.RogNativeMode.DYNAMIC

    fun ownsUltra(leases: List<PowerLease>, keys: Set<String>, fingerprint: String, uid: Int?): Boolean =
        uid != null && leases.size == keys.size && leases.map { it.key }.toSet() == keys &&
            leases.all { it.original == "9" && it.requested == "11" && it.fingerprint == fingerprint && it.uid == uid }

    data class Selectors(val global: Int?, val system: Int?, val game: Int?) {
        val mode get() = com.aistra.hail.rog.RogNativeModeProfile.decode(global, system, game)
        val xModePossible get() = game != 0 || global == 5 || system == 5
        fun permits(from: Int?, to: Int?): Boolean =
            !xModePossible && global in setOf(from, to) && system in setOf(from, to) &&
                global != null && system != null
    }
}
