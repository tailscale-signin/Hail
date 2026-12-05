package com.aistra.hail.firewall.utils

enum class FirewallOperationKind { ENABLE, DISABLE, DELTA, SCOPE, REAPPLY, RECOVER }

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
    val watcherActive: Boolean
) {
    val canRecover: Boolean get() = !success &&
        RecoveryEligibility.canRestore(backend, manualEnabled || manualIntent,
            recoveryRecords, automaticProtection, watcherActive)

    fun diagnosticSummary(): String = buildString {
        appendLine("Hail firewall diagnostic v1")
        appendLine("Operation: ${operation.name}")
        appendLine("Backend: ${backend.takeIf { it in setOf("SHIZUKU", "LADB", "ROOT", "VPN") } ?: "UNKNOWN"}")
        appendLine("Result: ${if (success && errors.isEmpty()) "SUCCESS" else if (success) "PARTIAL" else "FAILED"}")
        appendLine("Manual firewall enabled: $manualEnabled")
        appendLine("Manual firewall intent: $manualIntent")
        appendLine("Ownership/recovery records present or unreadable: $recoveryRecords")
        appendLine("Automatic protection present or pending: $automaticProtection")
        appendLine("Foreground watcher active: $watcherActive")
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
        "NO_TARGETS", "BACKEND_NOT_READY", "RECOVERY_REFUSED", "OPERATION_EXCEPTION", "PROFILE_SCAN_UNAVAILABLE",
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
        "SHIZUKU_MIGRATION_RECOVERY", "SHIZUKU_MIGRATION_DEFERRED", "ROOT_HELPER_VERSION",
        "ROOT_HELPER_START", "ROOT_REPLY_PENDING", "ROOT_WRITE_UNCERTAIN", "LADB_REPLY_UNCERTAIN",
        "UID_BATCH_SNAPSHOT", "UID_BATCH_READBACK", "UID_RULE_CONFLICT", "UID_RULE_UNCERTAIN",
        "UID_BATCH_REPLY_UNCERTAIN", "SHIZUKU_REPLY_UNCERTAIN",
        "LADB_AUTH_MISSING", "LADB_READ_TIMEOUT", "LADB_REPLY_TOO_LARGE", "LADB_ENDPOINT_OCCUPIED",
        "LADB_SETUP_FAILED", "LADB_STOP_RECOVERY", "LADB_STOP_LEGACY", "LADB_STOP_UNCONFIRMED",
        "LADB_STOP_BUSY"
    )
    private val codePattern = Regex("""\[([A-Z0-9_]+)]""")

    fun of(errors: Collection<String>): Set<String> = errors.flatMap { error ->
        val codes = codePattern.findAll(error).map { it.groupValues[1] }.filter { it in knownCodes }.toList()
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
            else -> "UNCLASSIFIED"
        }
    }
}
