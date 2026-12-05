package com.aistra.hail.app

import kotlinx.coroutines.delay

/** A full request supersedes scoped events; events after a take belong to the next scan. */
internal class FreezeReconcileRequests {
    data class Request(val packages: Set<String>?) {
        fun targets(tracked: Set<String>, retry: Set<String>): Set<String> =
            if (packages == null) tracked else (packages + retry).intersect(tracked)
    }

    private var pending = false
    private var full = false
    private val packages = linkedSetOf<String>()

    @Synchronized fun request(changed: Collection<String>? = null) {
        pending = true
        if (changed == null) {
            full = true
            packages.clear()
        } else if (!full) packages.addAll(changed)
    }

    suspend fun awaitBatch(debounceMillis: Long = 250L): Request? {
        delay(debounceMillis)
        return take()
    }

    @Synchronized private fun take(): Request? {
        if (!pending) return null
        val request = Request(if (full) null else packages.toSet())
        pending = false
        full = false
        packages.clear()
        return request
    }

    @Synchronized fun hasPending(): Boolean = pending
}
