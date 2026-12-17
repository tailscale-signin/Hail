package com.aistra.hail.firewall.utils

enum class FirewallOperationKind { ENABLE, DISABLE, DELTA, SCOPE, REAPPLY, RECOVER, RECONCILE }

/** The operation owns its errors; callers never read another operation's shared error state. */
data class FirewallOperationReceipt(
    val operation: FirewallOperationKind,
    val backend: String,
    val success: Boolean,
    val errors: Map<String, String>,
    val manualEnabled: Boolean,
    val manualIntent: Boolean,
    val recoveryRecords: Boolean,
    val automaticProtection: Boolean,
    val watcherActive: Boolean,
    val protection: FirewallProtectionState = if (manualEnabled) FirewallProtectionState.PARTIAL else FirewallProtectionState.DISABLED,
    val requestedCount: Int = 0,
    val verifiedCount: Int = 0,
    val pendingCount: Int = 0,
    val durationMs: Long = 0,
    val helper: FirewallHelperDiagnostics = FirewallHelperDiagnostics(),
    val journalRecords: Int? = null,
    val journalPending: Int? = null,
    val journalManual: Int? = null,
    val journalAutomatic: Int? = null,
    val pendingChain: Boolean = false,
    val pendingBlockCount: Int = 0,
    val pendingAllowCount: Int = 0,
    val watcherRestarts: Int? = null,
    val watcherSampleAgeMs: Long? = null,
    val pendingDiagnostics: FirewallPendingDiagnostics = FirewallPendingDiagnostics(unclassifiedTargets = pendingCount),
    val skippedNotInstalled: Set<String> = emptySet(),
    val watcherObservationOnly: Boolean? = null,
    val watcherStatus: String? = null,
    val watcherFallbackSampleAgeMs: Long? = null,
    val watcherLifecycleCounts: Map<String, Int> = emptyMap()
) {
    val canRecover: Boolean get() = !success &&
        RecoveryEligibility.canRestore(backend, manualEnabled || manualIntent,
            recoveryRecords, automaticProtection, watcherActive)

    fun diagnosticSummary(): String = buildString {
        appendLine("Hail firewall diagnostic v2")
        appendLine("Operation: ${operation.name}")
        appendLine("Backend: ${backend.takeIf { it in setOf("SHIZUKU", "LADB", "ROOT") } ?: "UNKNOWN"}")
        appendLine("Result: ${if (success && errors.isEmpty() && pendingCount == 0 && !pendingChain && pendingDiagnostics.outstandingFailures == 0) "SUCCESS" else if (success || verifiedCount > 0) "PARTIAL" else "FAILED"}")
        appendLine("Current operation result: ${if (success && errors.isEmpty()) "SUCCESS" else if (success) "PARTIAL" else "FAILED"}")
        appendLine("Error scope: CURRENT_OPERATION")
        appendLine("Protection: ${protection.name}")
        appendLine("Manual firewall enabled: $manualEnabled")
        appendLine("Manual firewall intent: $manualIntent")
        appendLine("Ownership/recovery records present or unreadable: $recoveryRecords")
        appendLine("Automatic protection present or pending: $automaticProtection")
        appendLine("Foreground watcher active: $watcherActive")
        appendLine("Foreground watcher start attempts after first: ${watcherRestarts?.takeIf { it >= 0 } ?: "UNKNOWN"}")
        appendLine("Foreground watcher restart counter scope: CURRENT_PROCESS_START_ATTEMPTS_AFTER_FIRST")
        listOf("startAttempts", "plannedStarts", "recoveryAttempts", "successfulSubscriptions", "failedStarts",
            "cancelledStarts", "binderInvalidations", "subscriptionFailures").forEach { counter ->
            appendLine("Foreground watcher $counter: ${watcherLifecycleCounts[counter]?.takeIf { it >= 0 } ?: "UNKNOWN"}")
        }
        appendLine("Foreground watcher sample age ms: ${watcherSampleAgeMs?.takeIf { it >= 0 } ?: "UNKNOWN"}")
        appendLine("Foreground watcher observation only: ${watcherObservationOnly ?: "UNKNOWN"}")
        appendLine("Foreground watcher health: ${watcherStatus?.takeIf { it in setOf("EVENT_OBSERVER_IDLE", "EVENT_OBSERVER_ACTIVE", "SUBSCRIPTION_CURRENT", "FALLBACK_CURRENT", "FOREGROUND_EVIDENCE_STALE", "INACTIVE") } ?: "UNKNOWN"}")
        appendLine("Foreground fallback sample age ms: ${watcherFallbackSampleAgeMs?.takeIf { it >= 0 } ?: "UNKNOWN"}")
        appendLine("Requested app targets: ${requestedCount.coerceAtLeast(0)}")
        appendLine("Verified app targets: ${verifiedCount.coerceAtLeast(0)}")
        appendLine("Pending app targets: ${pendingCount.coerceAtLeast(0)}")
        appendLine("Absent unowned app targets skipped: ${skippedNotInstalled.size}")
        appendLine("Pending block targets: ${pendingBlockCount.coerceAtLeast(0)}")
        appendLine("Pending allow targets: ${pendingAllowCount.coerceAtLeast(0)}")
        appendLine("Pending targets eligible for automatic retry: ${pendingDiagnostics.retryableTargets.coerceIn(0, pendingCount.coerceAtLeast(0))}")
        appendLine("Pending targets without automatic retry: ${(pendingCount - pendingDiagnostics.retryableTargets).coerceIn(0, pendingCount.coerceAtLeast(0))}")
        appendLine("Pending targets with unavailable failure reason: ${pendingDiagnostics.unclassifiedTargets.coerceIn(0, pendingCount.coerceAtLeast(0))}")
        appendLine("Pending last-failure categories: ${FirewallFailureCategories.sanitize(pendingDiagnostics.pendingCategories).joinToString(", ")}")
        appendLine("Outstanding saved failure records: ${pendingDiagnostics.outstandingFailures.coerceAtLeast(0)}")
        appendLine("Outstanding saved failure categories: ${FirewallFailureCategories.sanitize(pendingDiagnostics.outstandingCategories).joinToString(", ")}")
        appendLine("Chain reconciliation pending: $pendingChain")
        appendLine("Operation duration ms: ${durationMs.coerceAtLeast(0)}")
        appendLine("Journal records: ${journalRecords?.takeIf { it >= 0 } ?: "UNKNOWN"}")
        appendLine("Journal pending records: ${journalPending?.takeIf { it >= 0 } ?: "UNKNOWN"}")
        appendLine("Journal manual claims: ${journalManual?.takeIf { it >= 0 } ?: "UNKNOWN"}")
        appendLine("Journal automatic claims: ${journalAutomatic?.takeIf { it >= 0 } ?: "UNKNOWN"}")
        helper.appendTo(this)
        val verification = FirewallVerificationDetails.sanitized(errors.values)
        appendLine("Failed verification: ${verification.joinToString("; ").ifEmpty { "UNKNOWN" }}")
        appendLine("Error count: ${errors.size}")
        append("Categories: ${FirewallFailureCategories.of(errors.values).joinToString(", ")}")
    }
}

internal object RecoveryEligibility {
    fun canRestore(backend: String, manualIntent: Boolean, records: Boolean,
        automaticProtection: Boolean, watcherActive: Boolean): Boolean =
        backend in setOf("SHIZUKU", "LADB", "ROOT") && !manualIntent &&
            records && !automaticProtection && !watcherActive
}

/** Export only a fixed vocabulary, never arbitrary exception messages, package keys or log lines. */
internal object FirewallFailureCategories {
    private val knownCodes = setOf(
        "NO_TARGETS", "BACKEND_NOT_READY", "RECOVERY_REFUSED", "OPERATION_EXCEPTION", "PROFILE_SCAN_UNAVAILABLE", "POLICY_STORE_FAILED", "PACKAGE_STATE_UNAVAILABLE",
        "SNAPSHOT_TIMEOUT", "SNAPSHOT_READ_INCOMPLETE", "SNAPSHOT_PERMISSION", "SNAPSHOT_TOO_LARGE",
        "SNAPSHOT_PROCESS_EXIT", "SNAPSHOT_SERVICE_MISSING", "SNAPSHOT_CONFIG_READ",
        "SNAPSHOT_DUPLICATE_CONFIG", "SNAPSHOT_CONFIG_FORMAT", "SNAPSHOT_DUPLICATE_OR_UNORDERED_MAP",
        "SNAPSHOT_MAP_FORMAT", "SNAPSHOT_MAP_ROW", "SNAPSHOT_MAP_UID", "SNAPSHOT_MAP_FLAGS",
        "SNAPSHOT_ROW_UID_SYNTAX", "SNAPSHOT_ROW_EMPTY_PAYLOAD", "SNAPSHOT_ROW_HEADER",
        "SNAPSHOT_ROW_BITMAP", "SNAPSHOT_ROW_READBACK_REQUIRED",
        "SNAPSHOT_UID_SHAPE_KEY", "SNAPSHOT_UID_SHAPE_LABEL", "SNAPSHOT_UID_SHAPE_BRACKET", "SNAPSHOT_UID_SHAPE_HEX",
        "SNAPSHOT_UID_SHAPE_SIGNED", "SNAPSHOT_UID_SHAPE_NUMERIC", "SNAPSHOT_UID_SHAPE_MAP_HEADER",
        "SNAPSHOT_UID_SHAPE_ANDROID_NAME", "SNAPSHOT_UID_SHAPE_OTHER",
        "SNAPSHOT_MAP_PEER_UNFRAMED", "SNAPSHOT_MAP_PEER_UNKNOWN",
        "SNAPSHOT_MAP_TERMINATOR", "SNAPSHOT_MAP_READBACK", "SNAPSHOT_COMPAT_CAPTURE", "SNAPSHOT_COMPAT_BUSY",
        "SNAPSHOT_MAP_CHANGED", "SNAPSHOT_MAP_READ", "SNAPSHOT_CONFIG_MISSING",
        "SNAPSHOT_MAP_MISSING", "SNAPSHOT_CHAIN_MISMATCH", "SHIZUKU_BIND_EXCEPTION",
        "SHIZUKU_BIND_INVALIDATED", "SHIZUKU_BIND_TIMEOUT", "SHIZUKU_SERVER_TOO_OLD",
        "SHIZUKU_API_LINKAGE", "SHIZUKU_HEALTH_FAILED", "SHIZUKU_HEALTH_TIMEOUT", "SHIZUKU_HEALTH_BUSY",
        "SHIZUKU_MIGRATION_RECOVERY", "SHIZUKU_MIGRATION_DEFERRED", "SHIZUKU_HELPER_UPGRADE_REQUIRED", "ROOT_HELPER_VERSION",
        "ROOT_HELPER_START", "ROOT_REPLY_PENDING", "ROOT_WRITE_UNCERTAIN", "LADB_REPLY_UNCERTAIN",
        "UID_BATCH_SNAPSHOT", "UID_BATCH_READBACK", "UID_RULE_CONFLICT", "UID_RULE_UNCERTAIN", "UID_NOT_BLOCKABLE", "UID_UNRESOLVED", "PACKAGE_NOT_INSTALLED",
        "UID_BATCH_REPLY_UNCERTAIN", "SHIZUKU_REPLY_UNCERTAIN",
        "UID_READBACK_UNAVAILABLE", "UID_WRITE_REPLY_UNCERTAIN", "UID_CAPABILITY_UNAVAILABLE", "UID_CHAIN_READBACK", "UID_VERIFY_INTERRUPTED",
        "LADB_AUTH_MISSING", "LADB_READ_TIMEOUT", "LADB_REPLY_TOO_LARGE", "LADB_ENDPOINT_OCCUPIED",
        "LADB_SETUP_FAILED", "LADB_STOP_RECOVERY", "LADB_STOP_LEGACY", "LADB_STOP_UNCONFIRMED",
        "LADB_STOP_BUSY"
    )
    private val codePattern = Regex("""\[([A-Z0-9_]+)]""")
    private val fallbackCodes = setOf("OWNERSHIP_CONFLICT", "PERMISSION_OR_AUTH", "RECOVERY_REQUIRED",
        "BACKEND_UNAVAILABLE", "TIMEOUT", "SNAPSHOT_UNAVAILABLE", "READBACK_FAILED", "UNCLASSIFIED")

    fun sanitize(categories: Collection<String>): Set<String> = categories.filterTo(sortedSetOf()) {
        it in knownCodes || it in fallbackCodes
    }

    fun of(errors: Collection<String>): Set<String> = errors.flatMap { error ->
        val codes = codePattern.findAll(error).map { it.groupValues[1] }.filter { it in knownCodes || it in fallbackCodes }.toList()
        if (codes.isNotEmpty()) codes else listOf(classify(error))
    }.toSortedSet()

    private fun classify(error: String): String {
        val value = error.lowercase(java.util.Locale.ROOT)
        return when {
            "another firewall" in value || "another writer" in value || "ownership" in value -> "OWNERSHIP_CONFLICT"
            "permission" in value || "securityexception" in value || "unauthorized" in value -> "PERMISSION_OR_AUTH"
            "foreground restoration" in value || "recovery record" in value -> "RECOVERY_REQUIRED"
            "not responding" in value || "connection refused" in value || "binder" in value -> "BACKEND_UNAVAILABLE"
            "timeout" in value || "timed out" in value -> "TIMEOUT"
            "snapshot" in value || "owner map" in value -> "SNAPSHOT_UNAVAILABLE"
            "readback" in value -> "READBACK_FAILED"
            "unresolved" in value || "no uid" in value -> "UID_UNRESOLVED"
            "unsupported system uid" in value || "hail's own uid cannot be firewalled" in value ||
                "system uid is excluded" in value || "uid shares hail" in value ||
                "can't set firewall rule for system app" in value -> "UID_NOT_BLOCKABLE"
            "system uid package group could not be verified" in value -> "PACKAGE_STATE_UNAVAILABLE"
            else -> "UNCLASSIFIED"
        }
    }
}
