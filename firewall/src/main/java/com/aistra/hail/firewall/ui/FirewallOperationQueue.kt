package com.aistra.hail.firewall.ui

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** The queue owns accepted work; cancellation of a screen/service observer cannot cancel it. */
internal class FirewallOperationQueue(private val scope: CoroutineScope) {
    private val mutex = Mutex()

    fun <T> submit(onQueued: () -> Unit, onFinished: () -> Unit,
                   action: suspend () -> T): Deferred<T> {
        onQueued()
        return scope.async(start = CoroutineStart.UNDISPATCHED) {
            try { mutex.withLock { action() } } finally { onFinished() }
        }
    }
}
