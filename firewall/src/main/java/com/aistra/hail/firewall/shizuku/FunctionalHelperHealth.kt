package com.aistra.hail.firewall.shizuku

/** A completed helper transaction proves responsiveness, never network protection. */
internal class FunctionalHelperHealth {
    enum class Status { NOT_SAMPLED, RESPONSIVE, TIMED_OUT, BUSY, FAILED, CAPABILITY_UNAVAILABLE, INVALIDATED }
    data class Epoch(val connection: Long, val publication: Long)
    data class Snapshot(val epoch: Epoch? = null, val status: Status = Status.NOT_SAMPLED,
        val sampledAt: Long = -1, val durationMs: Long = 0)

    @Volatile private var current = Snapshot()

    @Synchronized fun select(epoch: Epoch) {
        if (current.epoch != epoch) current = Snapshot(epoch)
    }

    @Synchronized fun invalidate() { current = Snapshot(status = Status.INVALIDATED) }

    @Synchronized fun record(epoch: Epoch, status: Status, now: Long, durationMs: Long): Boolean {
        if (current.epoch != epoch) return false
        current = Snapshot(epoch, status, now, durationMs.coerceAtLeast(0))
        return true
    }

    fun recentlyResponsive(epoch: Epoch, now: Long, maxAgeMs: Long): Boolean {
        val value = current
        return value.epoch == epoch && value.status == Status.RESPONSIVE && value.sampledAt >= 0 &&
            now >= value.sampledAt && now - value.sampledAt < maxAgeMs
    }

    fun snapshot(): Snapshot = current
}
