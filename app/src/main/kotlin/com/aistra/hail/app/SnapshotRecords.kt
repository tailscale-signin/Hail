package com.aistra.hail.app

import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/** The same read policy is used for real package records and counting readers in regression tests. */
internal suspend fun <T> refreshSnapshotRecords(
    previous: Map<String, T>?,
    request: SnapshotInvalidations.Request,
    required: Collection<String>,
    installed: (T) -> Boolean,
    inventory: () -> Map<String, T>,
    find: (String) -> T?
): Map<String, T> {
    if (request.full || previous == null) {
        val records = inventory().toMutableMap()
        for (pkg in required.toSet() + request.packages.keys) {
            currentCoroutineContext().ensureActive()
            // OEM inventories can omit installed apps. Preserve the direct current-user fallback.
            if (records[pkg]?.let(installed) != true) find(pkg)?.let { records[pkg] = it }
        }
        return records
    }
    return previous.toMutableMap().apply {
        for (pkg in request.packages.keys) {
            currentCoroutineContext().ensureActive()
            val record = find(pkg)
            if (record == null) remove(pkg) else put(pkg, record)
        }
    }
}
