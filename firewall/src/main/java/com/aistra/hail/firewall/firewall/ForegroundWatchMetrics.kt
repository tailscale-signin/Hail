package com.aistra.hail.firewall.firewall

/** Process-local lifecycle counts. Starting after unlock is not a watcher failure. */
internal class ForegroundWatchMetrics {
    data class Snapshot(
        val startAttempts: Int = 0,
        val plannedStarts: Int = 0,
        val recoveryAttempts: Int = 0,
        val successfulSubscriptions: Int = 0,
        val failedStarts: Int = 0,
        val cancelledStarts: Int = 0,
        val binderInvalidations: Int = 0,
        val subscriptionFailures: Int = 0,
        val staleRecoveries: Int = 0,
        val disconnectedRecoveries: Int = 0,
        val lastStartReason: String? = null,
        val startReasons: Map<String, Int> = emptyMap()
    )

    private var current = Snapshot()
    private val pending = mutableSetOf<Long>()

    @Synchronized fun started(generation: Long, reason: String) {
        pending.add(generation)
        val recovery = reason == "STALE_SUBSCRIPTION" || reason == "DISCONNECTED"
        current = current.copy(
            startAttempts = current.startAttempts + 1,
            plannedStarts = current.plannedStarts + if (recovery) 0 else 1,
            recoveryAttempts = current.recoveryAttempts + if (recovery) 1 else 0,
            staleRecoveries = current.staleRecoveries + if (reason == "STALE_SUBSCRIPTION") 1 else 0,
            disconnectedRecoveries = current.disconnectedRecoveries + if (reason == "DISCONNECTED") 1 else 0,
            lastStartReason = reason,
            startReasons = current.startReasons + (reason to ((current.startReasons[reason] ?: 0) + 1))
        )
    }

    /** Late completion, duplicate failure, or cancellation cannot count a start twice. */
    @Synchronized fun completed(generation: Long, accepted: Boolean) {
        if (!pending.remove(generation)) return
        current = if (accepted) current.copy(successfulSubscriptions = current.successfulSubscriptions + 1)
        else current.copy(failedStarts = current.failedStarts + 1)
    }

    @Synchronized fun cancelled(generation: Long) {
        if (pending.remove(generation)) current = current.copy(cancelledStarts = current.cancelledStarts + 1)
    }

    @Synchronized fun binderInvalidated() {
        current = current.copy(binderInvalidations = current.binderInvalidations + 1)
    }

    @Synchronized fun subscriptionFailed() {
        current = current.copy(subscriptionFailures = current.subscriptionFailures + 1)
    }

    @Synchronized fun snapshot(): Snapshot = current
}
