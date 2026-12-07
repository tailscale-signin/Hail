package com.aistra.hail.firewall.trackers

import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

/** A nested, cancellation-safe admission pause. Never waits on a disk or scan lock. */
internal class TrackerScanAdmission {
    private val pauses = AtomicInteger()
    fun canStart(explicit: Boolean): Boolean = explicit || pauses.get() == 0

    fun pause(onResumed: () -> Unit): AutoCloseable {
        pauses.incrementAndGet()
        val released = AtomicBoolean(false)
        return AutoCloseable {
            if (released.compareAndSet(false, true) && pauses.decrementAndGet() == 0) onResumed()
        }
    }
}
