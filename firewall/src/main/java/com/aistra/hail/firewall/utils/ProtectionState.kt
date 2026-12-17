package com.aistra.hail.firewall.utils

/** Presentation of existing policy evidence. These values never authorize a firewall write. */
enum class ProtectionOwner { MANUAL, AUTOMATIC, LOCKDOWN }
enum class ProtectionState { VERIFIED_BLOCK, TEMPORARILY_ALLOWED, PENDING, UNSUPPORTED, UNVERIFIED, NO_HAIL_RULE }
enum class ProtectionEvidenceScope { SAVED_STATE_ONLY, SAVED_CURRENT_BOOT_RULE_READBACK, EXPLICIT_RULE_READBACK, FIXTURE_CONNECTIVITY }
enum class ProtectionNetworkScope { ALL_COVERED_NETWORKS, METERED_NETWORKS }
enum class ProtectionExclusion { PROTECTED_UID, CAPABILITY_UNAVAILABLE, APP_NOT_INSTALLED, IDENTITY_UNAVAILABLE, RULE_CONFLICT, TRANSIENT_FAILURE, CLEANUP_PENDING, UNKNOWN }

data class ProtectionTarget(
    val key: String,
    val owners: Set<ProtectionOwner> = emptySet(),
    val state: ProtectionState = ProtectionState.NO_HAIL_RULE,
    val pendingRelease: Boolean = false,
    val exclusion: ProtectionExclusion? = null,
    val evidenceScope: ProtectionEvidenceScope = ProtectionEvidenceScope.SAVED_STATE_ONLY,
    val networkScope: ProtectionNetworkScope = ProtectionNetworkScope.ALL_COVERED_NETWORKS,
    val failureCategories: Set<String> = emptySet(),
    val policyRevision: String = "",
    val manualPaused: Boolean = false,
    val pauseRestorePending: Boolean = false
) {
    val verified: Boolean get() = state == ProtectionState.VERIFIED_BLOCK
}

data class ProtectionSnapshot(
    val revision: String,
    val capturedElapsedRealtimeMs: Long,
    val currentBoot: Int,
    val manualRequested: Boolean,
    val manualState: FirewallProtectionState,
    val targets: Map<String, ProtectionTarget>,
    val manualPendingChain: Boolean = false,
    val evidenceAgeMs: Long? = null,
    val lastManualOperationAgeMs: Long? = null
) {
    val activeVerifiedKeys: Set<String> get() = targets.filterValues { it.verified }.keys
    val pendingKeys: Set<String> get() = targets.filterValues { it.pendingRelease || it.state in setOf(ProtectionState.PENDING, ProtectionState.UNVERIFIED) }.keys
    val unsupportedKeys: Set<String> get() = targets.filterValues { it.exclusion in setOf(ProtectionExclusion.PROTECTED_UID, ProtectionExclusion.CAPABILITY_UNAVAILABLE) }.keys
    fun target(key: String): ProtectionTarget = targets[key] ?: ProtectionTarget(key)
}

/** Pure precedence rules: a saved request never becomes a verified badge. */
internal object ProtectionStateModel {
    fun exclusion(categories: Set<String>, cleanup: Boolean): ProtectionExclusion? = when {
        cleanup -> ProtectionExclusion.CLEANUP_PENDING
        "UID_NOT_BLOCKABLE" in categories -> ProtectionExclusion.PROTECTED_UID
        categories.any { it in setOf("SHIZUKU_HELPER_UPGRADE_REQUIRED", "UNSUPPORTED_ANDROID", "CAPABILITY_UNAVAILABLE", "UID_CAPABILITY_UNAVAILABLE") } -> ProtectionExclusion.CAPABILITY_UNAVAILABLE
        "PACKAGE_NOT_INSTALLED" in categories -> ProtectionExclusion.APP_NOT_INSTALLED
        categories.any { it in setOf("UID_UNRESOLVED", "PACKAGE_STATE_UNAVAILABLE") } -> ProtectionExclusion.IDENTITY_UNAVAILABLE
        "UID_RULE_CONFLICT" in categories -> ProtectionExclusion.RULE_CONFLICT
        categories.isEmpty() -> null
        categories == setOf("UNCLASSIFIED") -> ProtectionExclusion.UNKNOWN
        else -> ProtectionExclusion.TRANSIENT_FAILURE
    }

    fun target(key: String, owners: Set<ProtectionOwner>, verified: Boolean, pending: Boolean,
        pendingRelease: Boolean, temporaryAllow: Boolean, categories: Set<String>, meteredOnly: Boolean): ProtectionTarget {
        val reason = exclusion(categories, pendingRelease)
        val state = when {
            verified -> ProtectionState.VERIFIED_BLOCK
            pendingRelease -> ProtectionState.PENDING
            reason in setOf(ProtectionExclusion.PROTECTED_UID, ProtectionExclusion.CAPABILITY_UNAVAILABLE) -> ProtectionState.UNSUPPORTED
            pending -> ProtectionState.PENDING
            temporaryAllow && owners.isNotEmpty() -> ProtectionState.TEMPORARILY_ALLOWED
            owners.isNotEmpty() -> ProtectionState.UNVERIFIED
            else -> ProtectionState.NO_HAIL_RULE
        }
        return ProtectionTarget(key, owners.toSet(), state, pendingRelease, reason,
            if (verified) ProtectionEvidenceScope.SAVED_CURRENT_BOOT_RULE_READBACK else ProtectionEvidenceScope.SAVED_STATE_ONLY,
            if (meteredOnly) ProtectionNetworkScope.METERED_NETWORKS else ProtectionNetworkScope.ALL_COVERED_NETWORKS,
            categories.toSet())
    }
}
