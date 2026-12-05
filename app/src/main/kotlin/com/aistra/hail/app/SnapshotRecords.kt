package com.aistra.hail.app

import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/** Warm deltas preserve unrelated rows; full reads retain direct OEM fallbacks for usable metadata. */
internal suspend fun <T> refreshSnapshotRecords(
    previous: Map<String, T>?,
    request: SnapshotInvalidations.Request,
    required: Collection<String>,
    installed: (T) -> Boolean,
    allowBulkInventory: Boolean = true,
    inventory: (includeRetainedSystem: Boolean) -> Map<String, T>,
    find: (String) -> T?
): Map<String, T> {
    if (request.full || previous == null) {
        val records = inventory(true).toMutableMap()
        for (pkg in required.toSet() + request.packages.keys) {
            currentCoroutineContext().ensureActive()
            // OEM inventories can omit installed apps. Preserve the direct current-user fallback.
            if (records[pkg]?.let(installed) != true) find(pkg)?.let { records[pkg] = it }
        }
        return records
    }
    // A warm bulk delta must not expand into a full retained-package scan or recheck
    // unrelated managed apps. Only use positive installed evidence for its dirty keys.
    val listed = if (allowBulkInventory && request.packages.size >= 8) inventory(false) else emptyMap()
    return previous.toMutableMap().apply {
        for (pkg in request.packages.keys) {
            currentCoroutineContext().ensureActive()
            val record = listed[pkg]?.takeIf(installed) ?: find(pkg)
            if (record == null) remove(pkg) else put(pkg, record)
        }
    }
}
