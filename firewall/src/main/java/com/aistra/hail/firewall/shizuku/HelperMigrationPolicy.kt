package com.aistra.hail.firewall.shizuku

/** The service identity is a protocol revision, not an app release number. */
internal object HelperMigrationPolicy {
    const val LEGACY_VERSION = 4607
    const val CURRENT_VERSION = 4713

    // API 12 only reports zero for a live service. Unknown/newer versions must
    // never be removed by guessing their version or ownership.
    fun isKnownLegacy(observedVersion: Int?): Boolean =
        observedVersion in setOf(LEGACY_VERSION, 4708, 4709, 4710, 4711, 4712)

    /** Stable diagnostic categories explain why a destructive replacement is forbidden. */
    fun replacementBlockers(observedVersion: Int, recoveryPending: Boolean, previouslyExposed: Boolean): Set<String> = buildSet {
        if (!isKnownLegacy(observedVersion)) add("UNKNOWN_OR_CURRENT_PROTOCOL")
        if (recoveryPending) add("ACTIVE_OWNERSHIP_OR_RECOVERY")
        if (previouslyExposed) add("HELPER_ALREADY_EXPOSED")
    }

    fun mayReplace(observedVersion: Int, recoveryPending: Boolean, previouslyExposed: Boolean): Boolean =
        replacementBlockers(observedVersion, recoveryPending, previouslyExposed).isEmpty()

    fun supportsUidBatches(observedVersion: Int?): Boolean = observedVersion in setOf(4709, 4710, 4711, 4712, CURRENT_VERSION)
    fun supportsDiagnostics(observedVersion: Int?): Boolean = observedVersion in setOf(4710, 4711, 4712, CURRENT_VERSION)
    fun supportsForegroundObserver(observedVersion: Int?): Boolean = observedVersion in setOf(4712, CURRENT_VERSION)

    /** An older live helper is retained until its ownership and leases are safely recovered. */
    fun describeUidReply(observedVersion: Int?, uid: Int, reply: String): String {
        val legacySystemUid = observedVersion in setOf(LEGACY_VERSION, 4708, 4709, 4710) &&
            uid >= 0 && uid % 100_000 in 1_000 until 10_000
        if (!legacySystemUid || !reply.startsWith("Error ")) return reply
        // Keep the original response framing, so neither a refusal nor a malformed
        // batch can become successful merely because its explanation is improved.
        val split = reply.indexOf(' ', "Error ".length)
        val prefix = if (split >= 0) reply.substring(0, split + 1) else "Error "
        return prefix + "[SHIZUKU_HELPER_UPGRADE_REQUIRED] Retained helper $observedVersion cannot handle system UID rules. " +
            "Restart the device and start Shizuku again to load the updated helper. " +
            "Recovery records were preserved. " + reply.removePrefix(prefix)
    }
}
