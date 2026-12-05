package com.aistra.hail.utils

/** At most one running refresh and one trailing refresh, regardless of the number of lifecycle events. */
internal class RefreshRequestGate {
    private var running = false
    private var requestedAgain = false

    @Synchronized fun request(): Boolean {
        if (running) {
            requestedAgain = true
            return false
        }
        running = true
        return true
    }

    @Synchronized fun complete(): Boolean {
        if (requestedAgain) {
            requestedAgain = false
            return true
        }
        running = false
        return false
    }
}
