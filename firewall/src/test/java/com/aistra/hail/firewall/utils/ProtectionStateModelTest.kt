package com.aistra.hail.firewall.utils

import org.junit.Assert.*
import org.junit.Test

class ProtectionStateModelTest {
    private fun state(verified: Boolean = false, pending: Boolean = false, release: Boolean = false,
        temporary: Boolean = false, errors: Set<String> = emptySet(), owners: Set<ProtectionOwner> = setOf(ProtectionOwner.MANUAL)) =
        ProtectionStateModel.target("com.example.app", owners, verified, pending, release, temporary, errors, false)

    @Test fun requestedPolicyDoesNotCreateVerifiedBadge() {
        assertEquals(ProtectionState.UNVERIFIED, state().state)
        assertEquals(ProtectionState.PENDING, state(pending = true).state)
        assertFalse(state(pending = true).verified)
        assertEquals(ProtectionEvidenceScope.SAVED_STATE_ONLY, state().evidenceScope)
    }

    @Test fun knownUnsupportedIsDistinctFromTransientPending() {
        assertEquals(ProtectionState.UNSUPPORTED, state(pending = true, errors = setOf("UID_NOT_BLOCKABLE")).state)
        assertEquals(ProtectionState.PENDING, state(pending = true, errors = setOf("UID_READBACK_UNAVAILABLE")).state)
        assertEquals(ProtectionExclusion.CAPABILITY_UNAVAILABLE, state(errors = setOf("SHIZUKU_HELPER_UPGRADE_REQUIRED")).exclusion)
    }

    @Test fun cleanupIsNeverHiddenByOldUnsupportedEvidence() {
        val target = state(release = true, errors = setOf("UID_NOT_BLOCKABLE"))
        assertEquals(ProtectionState.PENDING, target.state)
        assertEquals(ProtectionExclusion.CLEANUP_PENDING, target.exclusion)
    }

    @Test fun remainingIndependentOwnerKeepsVerifiedDenyVisible() {
        val target = state(verified = true, temporary = true, owners = setOf(ProtectionOwner.AUTOMATIC, ProtectionOwner.MANUAL))
        assertEquals(ProtectionState.VERIFIED_BLOCK, target.state)
        assertEquals(2, target.owners.size)
    }

    @Test fun temporaryAccessIsNotAnUnconditionalBlock() {
        assertEquals(ProtectionState.TEMPORARILY_ALLOWED, state(temporary = true).state)
        assertFalse(state(temporary = true).verified)
        assertEquals(ProtectionState.NO_HAIL_RULE, state(temporary = true, owners = emptySet()).state)
    }

    @Test fun operationSuccessCannotEraseOutstandingProtectionCounts() {
        val excluded = state(pending = true, errors = setOf("UID_NOT_BLOCKABLE"), owners = setOf(ProtectionOwner.AUTOMATIC))
        val snapshot = ProtectionSnapshot("revision", 200, 3, false, FirewallProtectionState.DISABLED,
            (1..4).associate { "excluded$it" to excluded.copy(key = "excluded$it") })
        assertEquals(4, snapshot.unsupportedKeys.size)
        assertTrue(snapshot.activeVerifiedKeys.isEmpty())
    }
}
