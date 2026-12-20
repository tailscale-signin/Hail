package com.aistra.hail.rog.power

/** A launch is only a hint to check real focus. A missed callback must not cost a full poll. */
internal class PowerProbeSchedule {
    private var target: String? = null
    private var retries = 0
    private var unavailable = 0

    fun launch(pkg: String) {
        target = pkg
        retries = 3
    }

    fun nextDelay(key: String?, failed: Boolean): Long {
        if (key == target) retries = 0
        if (failed) unavailable++ else unavailable = 0
        if (retries > 0) {
            retries--
            return 350L
        }
        target = null
        return if (unavailable in 1..2) 500L else 5_000L
    }
}
