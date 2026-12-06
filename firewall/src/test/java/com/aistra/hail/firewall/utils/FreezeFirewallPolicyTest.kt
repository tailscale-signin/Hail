package com.aistra.hail.firewall.utils

import org.junit.Assert.*
import org.junit.Test

class FreezeFirewallPolicyTest {
    private val aliases = setOf("app.one", "app.alias")

    @Test fun automaticOffCancelsAcquisitionRegardlessOfQueuedEventRevision() {
        assertTrue(FreezeFirewallPolicy.mayAcquireAutomatic(true, 3, 3))
        assertFalse(FreezeFirewallPolicy.mayAcquireAutomatic(false, 3, 3))
        assertFalse(FreezeFirewallPolicy.mayAcquireAutomatic(false, 3, 4))
        assertFalse("Re-enabling cannot revive an event queued before Off",
            FreezeFirewallPolicy.mayAcquireAutomatic(true, 3, 5))
    }

    @Test fun automaticOffCleanupIncludesEveryOwnerWithoutInferringOtherFrozenApps() {
        assertEquals(setOf("owned", "pending", "cleanup"), FreezeFirewallPolicy.automaticCleanupTargets(
            false, setOf("owned", "explicit"), setOf("pending"), setOf("cleanup"), setOf("explicit")))
        assertEquals(setOf("cleanup"), FreezeFirewallPolicy.automaticCleanupTargets(
            true, setOf("owned"), setOf("pending"), setOf("cleanup"), emptySet()))
        assertTrue(FreezeFirewallPolicy.automaticCleanupTargets(false, emptySet(), emptySet(),
            emptySet(), emptySet()).isEmpty())
    }

    @Test fun rebootWhileAutomaticOffCreatesNoAcquisitionDebt() {
        assertTrue(FreezeFirewallPolicy.rebootAcquisitions(10, 11, aliases, emptySet(),
            automaticEnabled = false).isEmpty())
        assertEquals(setOf("app.alias"), FreezeFirewallPolicy.rebootAcquisitions(10, 11, aliases,
            setOf("app.one"), automaticEnabled = true))
    }

    @Test fun automaticCleanupPreservesPendingManualClaimsUntilTheirExplicitAllow() {
        val retained = FreezeFirewallPolicy.retainedManualTargets(setOf("effective", "allow"), true,
            setOf("requested", "allow"), setOf("pending", "allow"), setOf("allow"))
        assertEquals(setOf("effective", "requested", "pending"), retained)
        assertFalse(FreezeFirewallPolicy.mayRelease(setOf("alias", "pending"), emptySet(), retained))
        assertTrue(FreezeFirewallPolicy.mayRelease(setOf("allow"), emptySet(), retained))
        assertEquals(setOf("effective"), FreezeFirewallPolicy.retainedManualTargets(
            setOf("effective", "allow"), false, setOf("requested"), setOf("pending"), setOf("allow")))
    }

    @Test fun automaticAcquisitionDistinguishesProtectedUidsFromMissingMetadata() {
        for (uid in listOf(1000, 9999, 10 * AppIds.PER_USER_RANGE + 1000)) {
            val error = requireNotNull(FreezeFirewallPolicy.eligibilityError(
                frozen = true, uid = uid, protectedAlias = false, blockable = true))
            assertEquals(setOf("UID_NOT_BLOCKABLE"), FirewallFailureCategories.of(listOf(error)))
        }
        val unresolved = requireNotNull(FreezeFirewallPolicy.eligibilityError(
            frozen = true, uid = null, protectedAlias = false, blockable = true))
        assertEquals(setOf("UID_UNRESOLVED"), FirewallFailureCategories.of(listOf(unresolved)))
        val unresolvedWithStaleCache = requireNotNull(FreezeFirewallPolicy.eligibilityError(
            frozen = true, uid = null, protectedAlias = false, blockable = false))
        assertEquals(setOf("UID_UNRESOLVED"), FirewallFailureCategories.of(listOf(unresolvedWithStaleCache)))
        assertNull(FreezeFirewallPolicy.eligibilityError(
            frozen = true, uid = 10000, protectedAlias = false, blockable = true))
        assertNull(FreezeFirewallPolicy.eligibilityError(
            frozen = true, uid = 10 * AppIds.PER_USER_RANGE + 10000, protectedAlias = false, blockable = true))
    }

    @Test fun cleanupDoesNotAcquireAutomaticSystemUidRestrictions() {
        for (uid in listOf(null, 1000, 9999, 10000)) {
            assertNull(FreezeFirewallPolicy.eligibilityError(
                frozen = false, uid = uid, protectedAlias = false, blockable = true))
        }
        for (frozen in listOf(false, true)) {
            assertEquals(setOf("UID_NOT_BLOCKABLE"), FirewallFailureCategories.of(listOf(requireNotNull(
                FreezeFirewallPolicy.eligibilityError(frozen, 10000, protectedAlias = true, blockable = true)))))
            assertEquals(setOf("UID_NOT_BLOCKABLE"), FirewallFailureCategories.of(listOf(requireNotNull(
                FreezeFirewallPolicy.eligibilityError(frozen, 999, protectedAlias = false, blockable = false)))))
        }
    }

    @Test fun scopedRetryKeepsPendingIntentWithoutClaimingUntrackedApps() {
        assertEquals(setOf("pending.app"), FreezeFirewallPolicy.retryKeys(
            setOf("verified.owner"), setOf("pending.app"),
            setOf("verified.owner", "pending.app", "untracked.app")))
    }

    @Test fun rebootRetriesAllOwnersUntilFreshVerification() {
        val owners = setOf("app.one", "app.alias")
        assertEquals(owners + "pending.app",
            FreezeFirewallPolicy.retryKeys(owners, setOf("pending.app"), emptySet()))
    }

    @Test fun verifiedOwnersDoNotAddUnrelatedWorkToPackageEvent() {
        val owners = setOf("app.one", "app.alias", "needs.verification")
        assertEquals(setOf("needs.verification"),
            FreezeFirewallPolicy.retryKeys(owners, setOf("app.one"), aliases))
        assertTrue(FreezeFirewallPolicy.retryKeys(aliases, emptySet(), aliases).isEmpty())
    }

    @Test fun existingManualDenyIsNotClaimedByFreeze() {
        assertFalse(FreezeFirewallPolicy.needsOwner(aliases, emptySet(), setOf("app.alias")))
    }

    @Test fun newlyFrozenAppOwnsRuleWithoutChangingUnrelatedManualRule() {
        assertTrue(FreezeFirewallPolicy.needsOwner(aliases, emptySet(), setOf("other.app")))
        assertTrue(FreezeFirewallPolicy.mayRelease(aliases, emptySet(), setOf("other.app")))
    }

    @Test fun sharedUidGetsIndependentFreezeReferences() {
        assertTrue(FreezeFirewallPolicy.needsOwner(aliases, setOf("app.one"), aliases))
        assertFalse(FreezeFirewallPolicy.mayRelease(aliases, setOf("app.alias"), emptySet()))
        assertTrue(FreezeFirewallPolicy.mayRelease(aliases, emptySet(), emptySet()))
    }

    @Test fun manualRuleAddedDuringFreezeSurvivesThaw() {
        assertFalse(FreezeFirewallPolicy.mayRelease(aliases, emptySet(), setOf("app.alias")))
    }

    @Test fun oldAutomaticRulesDoNotMasqueradeAsVerifiedAfterReboot() {
        val previous = setOf("app.one", "app.alias")
        val active = previous + "manual.app"
        assertEquals(setOf("manual.app"),
            FreezeFirewallPolicy.activeKeys(active, previous, emptySet(), setOf("manual.app")))
        assertEquals(active,
            FreezeFirewallPolicy.activeKeys(active, previous, previous, setOf("manual.app")))
        assertEquals(setOf("manual.app", "app.alias"),
            FreezeFirewallPolicy.activeKeys(active, previous, emptySet(), setOf("manual.app", "app.alias")))
    }

    @Test fun fullReconciliationIncludesAlreadyVerifiedOwnersButNeverDiscoversUntrackedApps() {
        val plan = FreezeFirewallPolicy.reconcileTargets(setOf("verified", "pending"),
            setOf("verified", "pending", "external.frozen"), emptySet(), emptySet(), emptySet())
        assertEquals(setOf("verified", "pending"), plan.frozen)
        assertTrue(plan.unknown.isEmpty())
    }

    @Test fun unknownAndConflictingMetadataNeverBecomeAcquisitionCandidates() {
        val plan = FreezeFirewallPolicy.reconcileTargets(setOf("unknown", "ambiguous", "known"),
            setOf("unknown", "ambiguous", "known"), setOf("ambiguous"), setOf("unknown"), emptySet())
        assertEquals(setOf("known"), plan.frozen)
        assertTrue(plan.thawed.isEmpty())
        assertEquals(setOf("unknown", "ambiguous"), plan.unknown)
    }

    @Test fun explicitReleaseWinsOverBothUnknownAndDelayedFrozenMetadata() {
        val plan = FreezeFirewallPolicy.reconcileTargets(setOf("release"), setOf("release"), emptySet(),
            setOf("release"), setOf("release"))
        assertTrue(plan.frozen.isEmpty())
        assertTrue(plan.unknown.isEmpty())
    }

    @Test fun sharedChainRepairRequiresCurrentPackageStateForEveryOwner() {
        val errors = listOf("[UID_CHAIN_READBACK]")
        assertFalse(FreezeFirewallPolicy.mayRestoreChain(setOf("one", "two"), setOf("one"), errors))
        assertFalse(FreezeFirewallPolicy.mayRestoreChain(emptySet(), setOf("one"), errors))
        assertTrue(FreezeFirewallPolicy.mayRestoreChain(setOf("one", "two"), setOf("one", "two"), errors))
    }

    @Test fun chainPermissionOrCapabilityFailureNeverAuthorizesRepair() {
        assertFalse(FreezeFirewallPolicy.mayRestoreChain(aliases, aliases,
            listOf("[UID_CHAIN_READBACK] [UID_READBACK_UNAVAILABLE] [SNAPSHOT_PERMISSION]")))
        assertFalse(FreezeFirewallPolicy.mayRestoreChain(aliases, aliases,
            listOf("[UID_CHAIN_READBACK] [UID_CAPABILITY_UNAVAILABLE]")))
        assertFalse(FreezeFirewallPolicy.mayRestoreChain(aliases, aliases, emptyList()))
    }

    @Test fun invalidatedCompletedOwnersNeverBecomeNewAcquisitions() {
        val frozen = setOf("completed.owner", "pending.owner", "pending.unowned", "fresh.owner")
        val pending = setOf("pending.owner", "pending.unowned", "fresh.owner", "unknown.pending")
        assertEquals(setOf("pending.owner", "pending.unowned"),
            FreezeFirewallPolicy.acquisitionCandidates(frozen, pending, setOf("fresh.owner")))
        assertTrue(FreezeFirewallPolicy.acquisitionCandidates(setOf("completed.owner"), emptySet(), emptySet()).isEmpty())
    }

    @Test fun onlyAKnownRebootCreatesReplacementAcquisitionDebt() {
        val owners = setOf("frozen", "unknown", "release")
        assertEquals(setOf("frozen", "unknown"),
            FreezeFirewallPolicy.rebootAcquisitions(10, 11, owners, setOf("release")))
        assertTrue(FreezeFirewallPolicy.rebootAcquisitions(11, 11, owners, emptySet()).isEmpty())
        assertTrue(FreezeFirewallPolicy.rebootAcquisitions(-1, 11, owners, emptySet()).isEmpty())
        assertTrue(FreezeFirewallPolicy.rebootAcquisitions(10, -1, owners, emptySet()).isEmpty())
    }

    @Test fun rebootDebtStillRequiresConfirmedFrozenStateAndHonorsRelease() {
        val owners = setOf("frozen", "unknown", "release")
        val debt = FreezeFirewallPolicy.rebootAcquisitions(10, 11, owners, setOf("release"))
        val plan = FreezeFirewallPolicy.reconcileTargets(owners, setOf("frozen", "release"), emptySet(),
            setOf("unknown"), setOf("release"))
        assertEquals(setOf("frozen"), FreezeFirewallPolicy.acquisitionCandidates(plan.frozen, debt, emptySet()))
        assertEquals(setOf("unknown"), plan.unknown)
    }

    @Test fun receiptsRetryOnlyTransientFailuresAndExportFixedCategories() {
        val result = FreezeFirewallReconcileResult(3, 0, 3, 0, mapOf(
            "private.unknown" to "[PACKAGE_STATE_UNAVAILABLE] secret",
            "private.read" to "[UID_CHAIN_READBACK] token=SECRET",
            "private.conflict" to "[UID_RULE_CONFLICT] private details"))
        assertEquals(setOf("private.unknown", "private.read"), result.retryable)
        assertEquals(setOf("PACKAGE_STATE_UNAVAILABLE", "UID_CHAIN_READBACK", "UID_RULE_CONFLICT"), result.categories)
        assertFalse(result.categories.toString().contains("private"))
        assertFalse(result.categories.toString().contains("SECRET"))
    }
}
