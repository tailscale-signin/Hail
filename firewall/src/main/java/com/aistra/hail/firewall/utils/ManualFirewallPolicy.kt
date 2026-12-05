package com.aistra.hail.firewall.utils

/** Requested policy is independent of the latest observed kernel state. */
enum class FirewallProtectionState { PROTECTED, PARTIAL, RECOVERING, FAILED, DISABLED }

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
        "READBACK_FAILED", "TIMEOUT", "BACKEND_UNAVAILABLE", "BACKEND_NOT_READY",
        "SNAPSHOT_TIMEOUT", "SNAPSHOT_COMPAT_BUSY", "SNAPSHOT_MAP_CHANGED", "SNAPSHOT_CHAIN_MISMATCH",
        "SHIZUKU_BIND_INVALIDATED", "SHIZUKU_BIND_TIMEOUT", "SHIZUKU_REPLY_UNCERTAIN",
        "UID_BATCH_READBACK", "UID_RULE_UNCERTAIN", "UID_BATCH_REPLY_UNCERTAIN",
        "UID_READBACK_UNAVAILABLE", "UID_WRITE_REPLY_UNCERTAIN", "UID_CHAIN_READBACK", "UID_VERIFY_INTERRUPTED",
        "ROOT_REPLY_PENDING", "ROOT_WRITE_UNCERTAIN", "LADB_REPLY_UNCERTAIN", "LADB_READ_TIMEOUT"
    )

    fun mayRetry(errors: Collection<String>): Boolean {
        val categories = FirewallFailureCategories.of(errors)
        return categories.isNotEmpty() && categories.all { it in retryable }
    }
}
