package com.aistra.hail.app

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/**
 * Serialize package and shared UID firewall mutations. Foreground requests may
 * pass unrelated queued work, but never an earlier overlapping package request.
 * A running Android transaction is never interrupted by priority.
 */
internal class PriorityMutationGate {
    enum class Priority { BACKGROUND, AUTOMATIC, BULK, MANUAL_FREEZE, MANUAL_UNFREEZE, LAUNCH }

    private class Ticket(val priority: Priority, val packages: Set<String>?) {
        val ready = CompletableDeferred<Unit>()
    }

    private val monitor = Any()
    private val waiting = mutableListOf<Ticket>()
    private var owner: Ticket? = null
    private var bypasses = 0

    suspend fun <T> withLock(
        priority: Priority = Priority.BACKGROUND,
        packages: Set<String>? = null,
        action: suspend () -> T
    ): T {
        val ticket = Ticket(priority, packages?.toSet())
        val admitted = synchronized(monitor) {
            waiting.add(ticket)
            chooseLocked()
        }
        admitted?.ready?.complete(Unit)
        try {
            ticket.ready.await()
            currentCoroutineContext().ensureActive()
            return action()
        } finally {
            val next = synchronized(monitor) {
                if (owner === ticket) owner = null else waiting.remove(ticket)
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
        return waiting.removeAt(selected).also { owner = it }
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
