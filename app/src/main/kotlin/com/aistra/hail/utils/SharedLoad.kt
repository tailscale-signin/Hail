package com.aistra.hail.utils

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.async

/** A cancelled consumer never cancels the load being awaited by another consumer. */
internal class SharedLoad<K, V>(private val scope: CoroutineScope, private val cancelWhenUnused: Boolean = false) {
    private class Entry<V>(val task: Deferred<V>, var consumers: Int = 0)
    private val pending = mutableMapOf<K, Entry<V>>()

    suspend fun await(key: K, load: suspend () -> V): V {
        val entry = synchronized(pending) {
            (pending[key]?.takeUnless { it.task.isCompleted } ?: Entry(scope.async(start = CoroutineStart.LAZY) { load() }).also { created ->
                pending[key] = created
                created.task.invokeOnCompletion {
                    synchronized(pending) { if (pending[key] === created) pending.remove(key) }
                }
            }).also { it.consumers++ }
        }
        try {
            entry.task.start()
            return entry.task.await()
        } finally {
            synchronized(pending) {
                entry.consumers--
                if (cancelWhenUnused && entry.consumers == 0 && !entry.task.isCompleted) {
                    if (pending[key] === entry) pending.remove(key)
                    entry.task.cancel()
                }
            }
        }
    }
}
