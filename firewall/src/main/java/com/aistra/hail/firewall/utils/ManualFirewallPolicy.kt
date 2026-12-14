package com.aistra.hail.firewall.utils

import com.aistra.hail.firewall.FirewallMode

/** Requested policy is independent of the latest observed kernel state. */
enum class FirewallProtectionState { PROTECTED, PARTIAL, RECOVERING, FAILED, DISABLED }

/** An intentionally empty dynamic policy differs from a nonempty request with no verified target. */
internal object ManualFirewallActivationPolicy {
    fun shouldEnable(mode: FirewallMode, requested: Collection<String>, verified: Collection<String>): Boolean =
        verified.any { it in requested } || (requested.isEmpty() && mode.allowsDynamicSelection())

    /** Cleanup already removed its allow targets from requested, so it cannot exhaust protection here. */
    fun allRequestedTargetsAbsent(intent: Boolean, requested: Set<String>, confirmedAbsent: Set<String>): Boolean =
        intent && requested.isNotEmpty() && confirmedAbsent.containsAll(requested)
}

internal data class ManualFirewallPolicy(
    val requested: Set<String> = emptySet(),
    val verified: Set<String> = emptySet(),
    val pendingBlocks: Set<String> = emptySet(),
    val pendingAllows: Set<String> = emptySet()
) {
    fun request(blocks: Set<String>, allows: Set<String>, replace: Boolean = false): ManualFirewallPolicy {
        require(blocks.intersect(allows).isEmpty())
        return copy(
            requested = if (replace) blocks else requested + blocks - allows,
            // An in-flight change invalidates the old observation, including an uncertain allow.
            verified = verified - blocks - allows,
            pendingBlocks = (if (replace) emptySet() else pendingBlocks) + blocks - allows,
            pendingAllows = pendingAllows + allows - blocks
        )
    }

    fun invalidate(keys: Set<String>): ManualFirewallPolicy = copy(
        verified = verified - keys,
        pendingBlocks = pendingBlocks + requested.intersect(keys) - pendingAllows
    )

    fun complete(blocks: Set<String>, allows: Set<String>): ManualFirewallPolicy = copy(
        verified = verified + blocks - allows,
        pendingBlocks = pendingBlocks - blocks,
        pendingAllows = pendingAllows - allows
    )

    fun protection(intent: Boolean, recovering: Boolean): FirewallProtectionState = when {
        recovering && (pendingBlocks.isNotEmpty() || pendingAllows.isNotEmpty()) -> FirewallProtectionState.RECOVERING
        pendingBlocks.isNotEmpty() || pendingAllows.isNotEmpty() ->
            if (verified.isNotEmpty()) FirewallProtectionState.PARTIAL else FirewallProtectionState.FAILED
        !intent -> FirewallProtectionState.DISABLED
        !verified.containsAll(requested) ->
            if (verified.isEmpty()) FirewallProtectionState.FAILED else FirewallProtectionState.PARTIAL
        else -> FirewallProtectionState.PROTECTED
    }
}

internal object FirewallRetryPolicy {
    val delaysMs = listOf(250L, 1_000L, 3_000L)
    private val retryable = setOf(
        "READBACK_FAILED", "TIMEOUT", "BACKEND_UNAVAILABLE", "BACKEND_NOT_READY", "PACKAGE_STATE_UNAVAILABLE",
        "SNAPSHOT_TIMEOUT", "SNAPSHOT_COMPAT_BUSY", "SNAPSHOT_MAP_CHANGED", "SNAPSHOT_CHAIN_MISMATCH",
        "SHIZUKU_BIND_INVALIDATED", "SHIZUKU_BIND_TIMEOUT", "SHIZUKU_REPLY_UNCERTAIN",
        "SHIZUKU_HEALTH_TIMEOUT", "SHIZUKU_HEALTH_BUSY", "SHIZUKU_HEALTH_FAILED",
        "UID_BATCH_READBACK", "UID_RULE_UNCERTAIN", "UID_BATCH_REPLY_UNCERTAIN",
        "UID_READBACK_UNAVAILABLE", "UID_WRITE_REPLY_UNCERTAIN", "UID_CHAIN_READBACK", "UID_VERIFY_INTERRUPTED",
        "ROOT_REPLY_PENDING", "ROOT_WRITE_UNCERTAIN", "LADB_REPLY_UNCERTAIN", "LADB_READ_TIMEOUT"
    )

    fun mayRetry(errors: Collection<String>): Boolean {
        val categories = FirewallFailureCategories.of(errors)
        return categories.isNotEmpty() && categories.all { it in retryable }
    }
}

/** A request arriving during the worker's final handoff must start one more bounded pass. */
internal class FirewallReconciliationGate {
    private val running = java.util.concurrent.atomic.AtomicBoolean(false)
    private val requested = java.util.concurrent.atomic.AtomicLong(0)

    fun isRunning(): Boolean = running.get()

    fun request(): Boolean {
        requested.incrementAndGet()
        return running.compareAndSet(false, true)
    }

    fun revision(): Long = requested.get()

    fun finish(servedRevision: Long): Boolean {
        running.set(false)
        return requested.get() != servedRevision && running.compareAndSet(false, true)
    }
}

internal object FirewallScopePolicy {
    /** A saved scope never authorizes a new deny or cancels a requested release. */
    fun migrationTargets(intent: Boolean, requested: Set<String>, pendingBlocks: Set<String>,
                         pendingAllows: Set<String>): Set<String> =
        if (intent) (requested + pendingBlocks) - pendingAllows else emptySet()

    fun isIsolated(uidAliases: Set<String>, changedKeys: Set<String>, manualClaims: Set<String>): Boolean =
        uidAliases.isNotEmpty() && (uidAliases - changedKeys).intersect(manualClaims).isEmpty()
}
