package com.aistra.hail.firewall.services

/**
 * Main-thread lifecycle decisions for the shared task observer. A foreground start
 * must be acknowledged before it can be stopped, even if its last consumer opts out
 * while Android is still creating the service. Worker reads use an immutable snapshot.
 */
internal class ForegroundDetectionLifecycle {
    enum class Phase { IDLE, STARTING, RUNNING, STOPPING }
    enum class Action { NONE, START, WAKE }
    data class Request(val revision: Long, val wanted: Boolean)

    @Volatile var request = Request(0, false)
        private set
    var phase = Phase.IDLE
        private set
    private var restartAfterStop = false

    fun request(wanted: Boolean): Action {
        request = Request(request.revision + 1, wanted)
        return when (phase) {
            Phase.IDLE -> if (wanted) { phase = Phase.STARTING; Action.START } else Action.NONE
            Phase.STARTING -> Action.NONE
            Phase.RUNNING -> Action.WAKE
            Phase.STOPPING -> { restartAfterStop = wanted; Action.NONE }
        }
    }

    /** A sticky system restart has no in-process start request to recover. */
    fun created(wantedAfterProcessRestart: Boolean) {
        if (phase == Phase.IDLE) {
            request = Request(request.revision + 1, wantedAfterProcessRestart)
            phase = Phase.STARTING
        }
    }

    fun acknowledged() { phase = Phase.RUNNING }

    fun canStop(revision: Long): Boolean = phase == Phase.RUNNING && request.revision == revision

    /** Android may reject an old startId when a newer start is already queued. */
    fun stopping(revision: Long, accepted: Boolean): Boolean {
        if (!accepted || !canStop(revision)) return false
        phase = Phase.STOPPING
        restartAfterStop = false
        return true
    }

    fun startFailed() {
        if (phase == Phase.STARTING) phase = Phase.IDLE
    }

    fun promotionFailed() {
        phase = Phase.STOPPING
        restartAfterStop = false
    }

    fun destroyed(): Action {
        // An observer failure does not create a restart loop. Only a new request
        // accepted after stopping began may restart the service automatically.
        val restart = phase == Phase.STOPPING && restartAfterStop && request.wanted
        phase = if (restart) Phase.STARTING else Phase.IDLE
        restartAfterStop = false
        return if (restart) Action.START else Action.NONE
    }

    companion object {
        fun required(automation: Boolean, manualRequested: Boolean, manualEnabled: Boolean,
            foregroundMode: Boolean, launchObserver: Boolean): Boolean =
            automation || (manualRequested && manualEnabled && (foregroundMode || launchObserver))
    }
}
