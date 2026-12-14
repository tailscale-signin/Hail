package com.aistra.hail.app

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/**
 * Serialize package and shared UID firewall mutations. Foreground requests may
 * pass unrelated queued work, but never an earlier overlapping package request.
 * A running Android transaction is never interrupted by priority.
 */
internal class PriorityMutationGate(private val nanoTime: () -> Long = System::nanoTime) {
    enum class Priority { BACKGROUND, AUTOMATIC, BULK, MANUAL_FREEZE, MANUAL_UNFREEZE, LAUNCH }

    private class Ticket(val priority: Priority, val packages: Set<String>?, val queuedAt: Long) {
        val ready = CompletableDeferred<Unit>()
        var admittedAt = queuedAt
    }

    private val monitor = Any()
    private val waiting = mutableListOf<Ticket>()
    private var owner: Ticket? = null
    private var bypasses = 0
    private var admissions = 0L
    private var cancellations = 0L
    private var peakWaiting = 0
    private var maximumWaitNanos = 0L
    private var totalWaitNanos = 0L
    private var priorityOvertakes = 0L
    private var completedHolds = 0L
    private var totalHoldNanos = 0L
    private var maximumHoldNanos = 0L
    data class Stats(val admissions: Long, val cancellations: Long, val waiting: Int,
        val peakWaiting: Int, val maximumWaitMs: Long, val totalWaitMs: Long, val priorityOvertakes: Long,
        val running: Boolean, val completedHolds: Long, val totalHoldMs: Long, val maximumHoldMs: Long)
    fun stats(): Stats = synchronized(monitor) {
        Stats(admissions, cancellations, waiting.size, peakWaiting, maximumWaitNanos / 1_000_000,
            totalWaitNanos / 1_000_000, priorityOvertakes, owner != null, completedHolds,
            totalHoldNanos / 1_000_000, maximumHoldNanos / 1_000_000)
    }

    suspend fun <T> withLock(
        priority: Priority = Priority.BACKGROUND,
        packages: Set<String>? = null,
        action: suspend () -> T
    ): T {
        val ticket = Ticket(priority, packages?.toSet(), nanoTime())
        val admitted = synchronized(monitor) {
            waiting.add(ticket)
            peakWaiting = maxOf(peakWaiting, waiting.size)
            chooseLocked()
        }
        admitted?.ready?.complete(Unit)
        try {
            ticket.ready.await()
            currentCoroutineContext().ensureActive()
            return action()
        } finally {
            val next = synchronized(monitor) {
                if (owner === ticket) {
                    val held = (nanoTime() - ticket.admittedAt).coerceAtLeast(0)
                    completedHolds++
                    totalHoldNanos += held
                    maximumHoldNanos = maxOf(maximumHoldNanos, held)
                    owner = null
                } else if (waiting.remove(ticket)) cancellations++
                chooseLocked()
            }
            next?.ready?.complete(Unit)
        }
    }

    private fun chooseLocked(): Ticket? {
        if (owner != null || waiting.isEmpty()) return null
        // Bound overtaking during sustained foreground traffic.
        var selected = 0
        if (bypasses < 8) {
            for (index in 1 until waiting.size) {
                val candidate = waiting[index]
                if (candidate.priority <= waiting[selected].priority) continue
                val targets = candidate.packages
                val conflicts = targets != null && (0 until index).any { earlier ->
                    waiting[earlier].packages?.any { it in targets } == true
                }
                if (!conflicts) selected = index
            }
        }
        bypasses = if (selected == 0) 0 else bypasses + 1
        if (selected != 0) priorityOvertakes++
        return waiting.removeAt(selected).also {
            owner = it
            admissions++
            it.admittedAt = nanoTime()
            val wait = (it.admittedAt - it.queuedAt).coerceAtLeast(0)
            maximumWaitNanos = maxOf(maximumWaitNanos, wait)
            totalWaitNanos += wait
        }
    }

    companion object {
        fun priority(source: String, frozen: Boolean, count: Int): Priority = when {
            source == "launch" -> Priority.LAUNCH
            source == "auto_freeze" -> Priority.AUTOMATIC
            count > 1 -> Priority.BULK
            frozen -> Priority.MANUAL_FREEZE
            else -> Priority.MANUAL_UNFREEZE
        }
    }
}
