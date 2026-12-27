package com.aistra.hail.app

import com.aistra.hail.utils.DecisionTrace

data class FreezeResult(
    val changed: Set<String>,
    val unchanged: Set<String>,
    val missing: Set<String>,
    val failed: Set<String>,
    val singleLabel: String? = null,
    val failureMessage: String? = null,
    val notInstalled: Set<String> = emptySet(),
    val failureReasons: Map<String, String> = emptyMap(),
    val retainedSettings: Set<String> = emptySet(),
    val firewallFailures: Map<String, String> = emptyMap(),
    /** Targets already frozen before this request, even if a durable setting or stop needed repair. */
    val previouslyFrozen: Set<String> = emptySet(),
    /** Installed apps verified disabled after suspension compatibility fallback. */
    val recoveryFallbacks: Set<String> = emptySet()
) {
    internal val hasFailures: Boolean
        get() = failed.isNotEmpty() || missing.isNotEmpty() || firewallFailures.isNotEmpty()

    /** Include targets skipped at admission so a cancelled queued request cannot look successful. */
    internal fun operationStatus(requested: Int): String {
        val accounted = changed.size + unchanged.size + notInstalled.size
        return when {
            !hasFailures && accounted == 0 -> "SKIPPED"
            !hasFailures && accounted >= requested -> "SUCCESS"
            confirmedInstalledCount > 0 || notInstalled.isNotEmpty() -> "PARTIAL"
            else -> "FAILED"
        }
    }

    /** Installed targets confirmed in the requested state, including targets already there. */
    val confirmedInstalledCount: Int
        get() = (changed + unchanged - retainedSettings).size

    /** Newly frozen installed apps, not all confirmed targets or repairs to existing freezes. */
    val newlyFrozenCount: Int
        get() = (changed - retainedSettings - previouslyFrozen).size

    /** Count only successfully thawed installed apps, not retained settings or failed targets. */
    val newlyUnfrozenCount: Int
        get() = (changed - retainedSettings - missing - notInstalled - failed - unchanged).size

    fun reachedTarget(pkg: String, freezing: Boolean = false) =
        pkg in changed || pkg in unchanged || (freezing && pkg in notInstalled)
}

internal object FreezeBatch {
    internal fun nextBatchLimit(current: Int, elapsedMs: Long): Int = when {
        elapsedMs > 300L -> (current / 2).coerceAtLeast(16)
        elapsedMs < 80L -> (current * 2).coerceAtMost(64)
        else -> current
    }

    fun run(packages: Collection<String>, self: String, frozen: Boolean,
            state: (String) -> AppInfo.State, trace: DecisionTrace? = null,
            adaptive: Boolean = false, nanoTime: () -> Long = System::nanoTime,
            apply: (List<String>) -> Set<String>): FreezeResult {
        // Ordinary taps and shortcut launches avoid all bulk collection allocation.
        if (packages.size == 1) return single(packages.first(), self, frozen, state, trace, apply)
        val pending = mutableListOf<String>()
        val changed = linkedSetOf<String>()
        val unchanged = linkedSetOf<String>()
        val missing = linkedSetOf<String>()
        val notInstalled = linkedSetOf<String>()
        val failed = linkedSetOf<String>()
        val seen = HashSet<String>()
        for (pkg in packages) {
            if (!seen.add(pkg)) {
                trace?.skipped(pkg, "Duplicate in the same request")
                continue
            }
            if (pkg == self) {
                trace?.skipped(pkg, "Hail cannot freeze itself")
                continue
            }
            val current = state(pkg)
            when {
                current == AppInfo.State.NOT_INSTALLED -> {
                    notInstalled.add(pkg)
                    trace?.skipped(pkg, "Retained for this device, not installed for this Android user")
                }
                current == AppInfo.State.NOT_FOUND -> {
                    missing.add(pkg)
                    trace?.skipped(pkg, "No installed package for this Android user")
                }
                (current == AppInfo.State.FROZEN) == frozen -> {
                    unchanged.add(pkg)
                    trace?.skipped(pkg, "Already in the requested state")
                }
                else -> {
                    pending.add(pkg)
                    trace?.event("eligible", pkg, "reason" to "Current state requires a change")
                }
            }
        }
        var offset = 0
        var limit = 64
        while (offset < pending.size) {
            val end = (offset + limit).coerceAtMost(pending.size)
            // Single targets do not allocate a chunk list or a secondary batch.
            val batch = if (offset == 0 && end == pending.size) pending else pending.subList(offset, end)
            trace?.event("batch_dispatched", null, "size" to batch.size)
            val started = if (adaptive) nanoTime() else 0L
            val succeeded = apply(batch)
            for (pkg in batch) {
                val success = pkg in succeeded
                if (success) changed.add(pkg) else failed.add(pkg)
                trace?.event("outcome", pkg, "result" to if (success) "changed" else "failed")
            }
            offset = end
            if (adaptive && offset < pending.size) {
                val elapsedMs = ((nanoTime() - started).coerceAtLeast(0L)) / 1_000_000L
                limit = nextBatchLimit(limit, elapsedMs)
                trace?.event("batch_tuned", null, "batchDurationMs" to elapsedMs, "nextLimit" to limit)
            }
        }
        return FreezeResult(changed, unchanged, missing, failed, notInstalled = notInstalled)
    }

    private fun single(pkg: String, self: String, frozen: Boolean, state: (String) -> AppInfo.State,
                       trace: DecisionTrace?, apply: (List<String>) -> Set<String>): FreezeResult {
        val empty = FreezeResult(emptySet(), emptySet(), emptySet(), emptySet())
        if (pkg == self) {
            trace?.skipped(pkg, "Hail cannot freeze itself")
            return empty
        }
        val current = state(pkg)
        return when {
            current == AppInfo.State.NOT_INSTALLED -> {
                trace?.skipped(pkg, "Retained for this device, not installed for this Android user")
                empty.copy(notInstalled = setOf(pkg))
            }
            current == AppInfo.State.NOT_FOUND -> {
                trace?.skipped(pkg, "No installed package for this Android user")
                empty.copy(missing = setOf(pkg))
            }
            (current == AppInfo.State.FROZEN) == frozen -> {
                trace?.skipped(pkg, "Already in the requested state")
                empty.copy(unchanged = setOf(pkg))
            }
            else -> {
                trace?.event("eligible", pkg, "reason" to "Current state requires a change")
                trace?.event("batch_dispatched", null, "size" to 1)
                val success = pkg in apply(listOf(pkg))
                trace?.event("outcome", pkg, "result" to if (success) "changed" else "failed")
                if (success) empty.copy(changed = setOf(pkg)) else empty.copy(failed = setOf(pkg))
            }
        }
    }
}
