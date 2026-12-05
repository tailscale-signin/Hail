package com.aistra.hail.firewall.shizuku

/** The service identity is a protocol revision, not an app release number. */
internal object HelperMigrationPolicy {
    const val LEGACY_VERSION = 4607
    const val CURRENT_VERSION = 4710

    // API 12 only reports zero for a live service. Unknown/newer versions must
    // never be removed by guessing their version or ownership.
    fun mayReplace(observedVersion: Int, recoveryPending: Boolean, previouslyExposed: Boolean): Boolean =
        observedVersion in setOf(LEGACY_VERSION, 4708, 4709) && !recoveryPending && !previouslyExposed

    fun supportsUidBatches(observedVersion: Int?): Boolean = observedVersion in setOf(4709, CURRENT_VERSION)
    fun supportsDiagnostics(observedVersion: Int?): Boolean = observedVersion == CURRENT_VERSION
}
