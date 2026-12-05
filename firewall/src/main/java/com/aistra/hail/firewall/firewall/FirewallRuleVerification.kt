package com.aistra.hail.firewall.firewall

/** Fresh observations validate a prior claim; they never grant ownership or authorize a write. */
internal object FirewallRuleVerification {
    fun chainError(before: Result<Boolean>, after: Result<Boolean>): String? = when {
        before.isFailure || after.isFailure ->
            "stage=CHAIN_VERIFY expected=1 observed=UNKNOWN [UID_CHAIN_READBACK] [UID_READBACK_UNAVAILABLE]" +
                failureEvidence(listOfNotNull(before.exceptionOrNull(), after.exceptionOrNull()))
        before.getOrNull() != true || after.getOrNull() != true ->
            "stage=CHAIN_VERIFY expected=1 observed=0 [UID_CHAIN_READBACK]"
        else -> null
    }

    fun ruleError(record: FirewallOwnership.Record?, key: String, observed: Result<Int>): String? = when {
        record == null -> "No Hail ownership record for this rule [UID_RULE_CONFLICT]"
        record.keys.isEmpty() || key !in record.keys ->
            "The recorded UID identity does not match this app [UID_RULE_CONFLICT]"
        record.pending == 0 || (record.pending == null && record.last != 2 && !record.leased) ->
            "The recorded rule no longer requests a deny [UID_RULE_CONFLICT]"
        observed.isFailure ->
            "stage=VERIFY expected=2 observed=UNKNOWN [UID_READBACK_UNAVAILABLE]" +
                failureEvidence(listOf(checkNotNull(observed.exceptionOrNull())))
        !record.accepts(observed.getOrThrow()) ->
            "stage=VERIFY expected=2 observed=${observed.getOrNull()?.takeIf { it == 0 || it == 2 } ?: "UNKNOWN"} [UID_RULE_CONFLICT]"
        observed.getOrNull() != 2 ->
            "stage=VERIFY expected=2 observed=${observed.getOrNull()?.takeIf { it == 0 } ?: "UNKNOWN"} [UID_BATCH_READBACK]"
        else -> null
    }
    fun unavailableError(failure: Throwable): String =
        "Fresh ownership verification unavailable [UID_READBACK_UNAVAILABLE]" + failureEvidence(listOf(failure))

    /** Preserve classification without exposing arbitrary helper messages or identities. */
    private fun failureEvidence(failures: List<Throwable>): String {
        val codes = linkedSetOf<String>()
        for (failure in failures) {
            var cause: Throwable? = failure
            repeat(8) {
                val current = cause ?: return@repeat
                val message = current.message.orEmpty()
                Regex("\\[([A-Z0-9_]+)]").findAll(message).take(16).forEach { codes.add(it.groupValues[1]) }
                if (current is SecurityException || "permission" in message.lowercase(java.util.Locale.ROOT) ||
                    "securityexception" in message.lowercase(java.util.Locale.ROOT) ||
                    "unauthorized" in message.lowercase(java.util.Locale.ROOT)) codes.add("SNAPSHOT_PERMISSION")
                if (current is NoSuchMethodException || current is UnsupportedOperationException) codes.add("UID_CAPABILITY_UNAVAILABLE")
                cause = current.cause?.takeUnless { it === current }
            }
        }
        return codes.joinToString("") { " [$it]" }
    }

}
