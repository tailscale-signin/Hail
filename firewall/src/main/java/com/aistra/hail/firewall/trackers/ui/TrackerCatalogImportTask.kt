package com.aistra.hail.firewall.trackers.ui

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/** The supplied scope belongs to the retained owner, never to an Activity or a result observer. */
internal class TrackerCatalogImportTask(
    private val scope: CoroutineScope,
    private val importCatalog: suspend (String) -> Long,
) {
    sealed interface State {
        data object Idle : State
        data object Importing : State
        data class Installed(val revision: Long) : State
        data object Rejected : State
    }

    private val current = MutableStateFlow<State>(State.Idle)
    val state = current.asStateFlow()

    /** Saved Activity state may restore a terminal result, but never replace a retained task. */
    fun restoreOutcome(revision: Long) {
        if (revision == 0L) return
        current.compareAndSet(State.Idle, if (revision > 0L) State.Installed(revision) else State.Rejected)
    }

    fun start(uri: String): Boolean {
        if (!current.compareAndSet(State.Idle, State.Importing)) return false
        scope.launch {
            try {
                val revision = importCatalog(uri)
                require(revision > 0L)
                current.value = State.Installed(revision)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                current.value = State.Rejected
            }
        }
        return true
    }
}
