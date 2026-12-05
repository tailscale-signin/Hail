package com.aistra.hail.ui.home

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/** Admit on the caller's thread, before dispatch, and keep each user's later overlapping intent. */
internal class HomeActionGate {
    data class Request(val packages: Set<String>, val frozen: Boolean, val mode: String, val user: Int,
                       val removeAfter: Boolean = false)
    data class State(val active: Int = 0, val completed: Long = 0,
                     val pendingPackages: Set<String> = emptySet())
    private class Entry(val request: Request, var running: Boolean = true)

    private val entries = mutableListOf<Entry>()
    private val current = MutableStateFlow(State())
    val state = current.asStateFlow()

    @Synchronized fun wouldJoin(request: Request): Boolean {
        // An opposite or partially overlapping action after the matching request changes the
        // final intent. freeze(A), unfreeze(A), freeze(A) must therefore admit all three.
        val latest = entries.lastOrNull { entry ->
            entry.request.user == request.user &&
                (entry.request.packages == request.packages || entry.request.packages.any { it in request.packages })
        }
        return latest?.running == true && latest.request == request
    }

    fun launch(scope: CoroutineScope, request: Request, action: suspend CoroutineScope.() -> Unit): Job? {
        val entry = synchronized(this) {
            // Do not retain a caller's mutable selection, even if dispatch is delayed.
            val captured = request.copy(packages = request.packages.toSet())
            if (wouldJoin(captured)) return null
            Entry(captured).also {
                entries.add(it)
                current.value = current.value.copy(active = current.value.active + 1,
                    pendingPackages = pendingPackages())
            }
        }
        return try {
            scope.launch(block = action).also { job ->
                // A canceled owner can prevent the coroutine body (and its finally) from starting.
                // Completion still releases admission, including failure and lifecycle destruction.
                job.invokeOnCompletion { complete(entry) }
            }
        } catch (error: Throwable) {
            complete(entry)
            throw error
        }
    }

    private fun pendingPackages(): Set<String> =
        entries.filter { it.running }.flatMapTo(linkedSetOf()) { it.request.packages }

    @Synchronized private fun complete(entry: Entry) {
        if (!entry.running) return
        entry.running = false
        // Keep a completed later intent until earlier work finishes; it must still break a match.
        while (entries.firstOrNull()?.running == false) entries.removeAt(0)
        current.value = State(current.value.active - 1, current.value.completed + 1, pendingPackages())
    }
}
