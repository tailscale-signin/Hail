package com.aistra.hail.rog.power

/** X Mode and unreadable game-mode state take priority over automation. */
internal object AsusSelectorPolicy {
    data class Selectors(val global: Int?, val system: Int?, val game: Int?) {
        val mode get() = com.aistra.hail.rog.RogNativeModeProfile.decode(global, system, game)
        val xModePossible get() = game != 0 || global == 5 || system == 5
        fun permits(from: Int?, to: Int?): Boolean =
            !xModePossible && global in setOf(from, to) && system in setOf(from, to) &&
                global != null && system != null
    }
}
