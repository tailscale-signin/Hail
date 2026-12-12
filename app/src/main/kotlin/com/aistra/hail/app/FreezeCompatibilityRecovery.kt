package com.aistra.hail.app

/** The fallback is a retry of the user's original Disable request, never an upgrade of Suspend. */
internal object FreezeCompatibilityRecovery {
    fun allowed(originalDisable: Boolean, freezing: Boolean, rebootSafeRoute: Boolean,
                ownsPrivacyJournal: Boolean, explicitRefusal: Boolean) =
        originalDisable && freezing && rebootSafeRoute && !ownsPrivacyJournal && explicitRefusal

    /** Bulk controls target running/installable apps; retained settings remain an explicit per-app action. */
    fun installedOnly(requested: Boolean, targetCount: Int, ownsPrivacyJournal: Boolean) =
        requested || (targetCount > 1 && !ownsPrivacyJournal)

    /** Shared by AppManager and the backend integration tests; only genuine failed candidates retry. */
    suspend fun recover(primary: FreezeResult, candidates: Set<String>, originalDisable: Boolean,
                        freezing: Boolean, rebootSafeRoute: Boolean, ownsPrivacyJournal: Boolean,
                        applyOriginalDisable: suspend (Set<String>) -> FreezeResult): FreezeResult {
        if (!allowed(originalDisable, freezing, rebootSafeRoute, ownsPrivacyJournal, candidates.isNotEmpty())) return primary
        val retry = candidates.intersect(primary.failed)
        return if (retry.isEmpty()) primary else merge(primary, applyOriginalDisable(retry))
    }

    /** Replace an earlier failed attempt only with a verified result or confirmed absent target. */
    fun merge(primary: FreezeResult, recovery: FreezeResult): FreezeResult {
        val resolved = recovery.changed + recovery.unchanged + recovery.notInstalled + recovery.missing
        return FreezeResult(
            changed = primary.changed + recovery.changed,
            unchanged = (primary.unchanged + recovery.unchanged) - recovery.changed,
            missing = (primary.missing - resolved) + recovery.missing,
            failed = (primary.failed - resolved) + recovery.failed,
            singleLabel = primary.singleLabel ?: recovery.singleLabel,
            notInstalled = primary.notInstalled + recovery.notInstalled,
            failureReasons = primary.failureReasons.filterKeys { it !in resolved } + recovery.failureReasons,
            retainedSettings = primary.retainedSettings + recovery.retainedSettings,
            firewallFailures = primary.firewallFailures + recovery.firewallFailures,
            previouslyFrozen = primary.previouslyFrozen + recovery.previouslyFrozen,
            recoveryFallbacks = primary.recoveryFallbacks + recovery.recoveryFallbacks
        )
    }
}
