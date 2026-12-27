package com.aistra.hail.privacy

import org.junit.Assert.*
import org.junit.Test

class PrivacyAutomationPolicyTest {
    @Test fun absentBackendReadbackAfterIdentityCheckRetainsTheReleaseReceipt() {
        val ledger = LockdownLedger(targets = setOf("app"), owned = setOf("app"), identities = mapOf("app" to "1:2"))
        val review = ledger.reviewInstallations(ledger.releaseRecovery) { InstallationRead.Present("1:2") }
        val backendConfirmed = emptySet<String>()
        val retry = ledger.released(review.matching intersect backendConfirmed)
        assertTrue(retry.permitsRelease(setOf("app")))
        val removed = retry.reviewInstallations(retry.releaseRecovery) { InstallationRead.Removed }
        assertTrue(retry.forget(removed.changed).releaseRecovery.isEmpty())
    }

    @Test fun invalidRefreezeInputNeverSavesAPartialValue() {
        assertEquals(1, PrivacyAutomationPolicy.parseDelay("1"))
        assertEquals(300, PrivacyAutomationPolicy.parseDelay("300"))
        for (input in listOf("", "0", "301", "2000", "-12", "+9", "1.2", "3s", " 41")) {
            assertNull(input, PrivacyAutomationPolicy.parseDelay(input))
        }
    }

    @Test fun lockdownCanAlwaysBeReleasedButNewRequestsNeedAndroid13() {
        assertFalse(PrivacyAutomationPolicy.mayToggleLockdown(30, false))
        assertFalse(PrivacyAutomationPolicy.mayToggleLockdown(32, false))
        assertTrue(PrivacyAutomationPolicy.mayToggleLockdown(32, true))
        assertTrue(PrivacyAutomationPolicy.mayToggleLockdown(33, false))
        assertTrue(PrivacyAutomationPolicy.mayToggleLockdown(33, true))
    }

    @Test fun transientLookupFailurePreservesOwnershipWithoutAuthorizingMutations() {
        val ids = mapOf("installed" to "1:10", "unavailable" to "2:20", "replaced" to "3:30", "removed" to "4:40")
        val ledger = LockdownLedger(targets = ids.keys, owned = ids.keys, identities = ids)
        val first = ledger.reviewInstallations(ledger.releaseRecovery) {
            when (it) {
                "installed" -> InstallationRead.Present("1:10")
                "replaced" -> InstallationRead.Present("3:31")
                "removed" -> InstallationRead.Removed
                else -> InstallationRead.Unavailable
            }
        }
        assertEquals(setOf("installed"), first.matching)
        assertEquals(setOf("replaced", "removed"), first.changed)
        val pending = ledger.forget(first.changed).released(first.matching)
        assertEquals(setOf("unavailable"), pending.releaseRecovery)
        val retry = pending.reviewInstallations(pending.releaseRecovery) { InstallationRead.Present(ids.getValue(it)) }
        assertEquals(pending.releaseRecovery, retry.matching)
    }

    @Test fun releaseNeverOwnsAnAppThatWasAlreadyFrozen() {
        val ledger = LockdownLedger(requested = true, targets = setOf("already.frozen", "new.freeze"))
            .enlist(setOf("new.freeze"))
            .applied(setOf("already.frozen", "new.freeze"))
        assertEquals(setOf("new.freeze"), ledger.releaseRecovery)
    }

    @Test fun interruptedMutationKeepsUnknownOutcomeUntilReadbackOrRelease() {
        val beforeWrite = LockdownLedger(requested = true, targets = setOf("one.app", "two.app"))
            .enlist(setOf("one.app", "two.app"))
        val partial = beforeWrite.applied(setOf("one.app"))
        assertEquals(setOf("one.app"), partial.owned)
        assertEquals(setOf("two.app"), partial.pending)
        assertEquals(setOf("one.app", "two.app"), partial.copy(requested = false).releaseRecovery)
        assertEquals(setOf("two.app"), partial.released(setOf("one.app")).releaseRecovery)
    }

    @Test fun manualActionDuringAnUncertainWriteAlwaysWinsOverLateSuccess() {
        val pending = LockdownLedger(requested = true, targets = setOf("one.app"))
            .enlist(setOf("one.app"))
        val manual = pending.relinquish(setOf("one.app"))
        val late = manual.applied(setOf("one.app"))
        assertTrue(late.releaseRecovery.isEmpty())
        assertTrue(late.freezeRecovery.isEmpty())
        assertEquals(setOf("one.app"), late.targets) // Independently owned network lockdown remains explicit.
    }

    @Test fun queuedFreezeRechecksManualOverridesBeforeEveryMutation() {
        val queued = setOf("one.app", "two.app")
        val requested = LockdownLedger(requested = true, targets = queued)
        assertTrue(requested.permitsFreeze(queued))
        val afterManualChange = requested.relinquish(setOf("one.app"))
        assertFalse(afterManualChange.permitsFreeze(queued))
        assertTrue(afterManualChange.permitsFreeze(setOf("two.app")))
        assertFalse(requested.copy(requested = false).permitsFreeze(queued))
        assertFalse(requested.permitsFreeze(setOf("unselected.app")))
    }

    @Test fun queuedReleaseCannotThawNewManualOrReplacementOwnership() {
        val packages = setOf("one.app", "two.app")
        val requested = LockdownLedger(requested = true, targets = packages)
            .enlist(packages).applied(packages)
        assertFalse(requested.permitsRelease(packages))
        val releasing = requested.copy(requested = false)
        assertTrue(releasing.permitsRelease(packages))
        assertFalse(releasing.relinquish(setOf("one.app")).permitsRelease(packages))
        assertFalse(releasing.forget(setOf("two.app")).permitsRelease(packages))
        assertFalse(releasing.permitsRelease(setOf("never.owned")))
    }

    @Test fun replacementInstallCannotInheritOldFreezeOwnership() {
        val state = LockdownLedger(requested = true, targets = setOf("one.app", "two.app"),
            owned = setOf("one.app"), pending = setOf("two.app"),
            identities = mapOf("one.app" to "10100:10", "two.app" to "10101:20"))
        val after = state.forget(setOf("one.app"))
        assertFalse("one.app" in after.freezeRecovery)
        assertFalse("one.app" in after.releaseRecovery)
        assertFalse("one.app" in after.identities)
        assertEquals(setOf("two.app"), after.targets)
    }

    @Test fun unselectedPackageCannotAcquireOwnershipThroughABatchReceipt() {
        val state = LockdownLedger(requested = true, targets = setOf("one.app"))
            .enlist(setOf("one.app", "unselected.app"))
            .applied(setOf("one.app", "unselected.app"))
        assertEquals(setOf("one.app"), state.releaseRecovery)
    }

    @Test fun duplicateTaskCallbacksNeverScheduleAdditionalWork() {
        val policy = RefreezePolicy()
        assertNull(policy.observe("one.app", setOf("one.app")))
        repeat(50) { assertNull(policy.observe("one.app", setOf("one.app"))) }
        val ticket = policy.observe("two.app", setOf("one.app"))!!
        assertTrue(policy.current(ticket, "two.app"))
        repeat(50) { assertNull(policy.observe("two.app", setOf("one.app"))) }
    }

    @Test fun returningToAnAppInvalidatesItsPendingRefreeze() {
        val policy = RefreezePolicy()
        policy.observe("one.app", setOf("one.app"))
        val ticket = policy.observe("two.app", setOf("one.app"))!!
        policy.observe("one.app", setOf("one.app"))
        assertFalse(policy.current(ticket, "one.app"))
        val next = policy.observe("three.app", setOf("one.app"))!!
        assertFalse(policy.current(ticket, "three.app"))
        assertTrue(policy.current(next, "three.app"))
    }

    @Test fun successiveAppSwitchesDoNotLoseEarlierDepartureProtection() {
        val policy = RefreezePolicy()
        val managed = setOf("one.app", "two.app")
        policy.observe("one.app", managed)
        val first = policy.observe("two.app", managed)!!
        val second = policy.observe("three.app", managed)!!
        assertTrue(policy.current(first, "three.app"))
        assertTrue(policy.current(second, "three.app"))
    }

    @Test fun screenOffLostBackendOrUnreadableForegroundNeverFreezesTheLastVisibleApp() {
        val policy = RefreezePolicy()
        policy.observe("one.app", setOf("one.app"))
        val ticket = policy.observe("two.app", setOf("one.app"))!!
        assertFalse(policy.current(ticket, null))
        policy.observe(null, setOf("one.app"))
        assertFalse(policy.current(ticket, "two.app"))
        policy.observe("two.app", setOf("one.app"))
        assertFalse(policy.current(ticket, "two.app"))
    }

    @Test fun manualMutationCancelsOnlyItsOwnPendingRefreeze() {
        val policy = RefreezePolicy()
        val managed = setOf("one.app", "two.app")
        policy.observe("one.app", managed)
        val first = policy.observe("two.app", managed)!!
        val second = policy.observe("three.app", managed)!!
        policy.cancel("one.app")
        assertFalse(policy.current(first, "three.app"))
        assertTrue(policy.current(second, "three.app"))
    }

    @Test fun identicalPackageNamesInDifferentAndroidUsersAreDifferentTasks() {
        val policy = RefreezePolicy()
        val managed = setOf("10:one.app")
        policy.observe("10:one.app", managed)
        val ticket = policy.observe("one.app", managed)!!
        assertTrue(policy.current(ticket, "one.app"))
        assertFalse(policy.current(ticket, "10:one.app"))
    }

    @Test fun everyAutomationExclusionIsEnforcedAndDelaysStayBounded() {
        assertTrue(PrivacyAutomationPolicy.mayFreeze(true, false, false, false, false, false))
        assertFalse(PrivacyAutomationPolicy.mayFreeze(false, false, false, false, false, false))
        for (excluded in 0..4) {
            val flags = BooleanArray(5) { it == excluded }
            assertFalse(PrivacyAutomationPolicy.mayFreeze(true, flags[0], flags[1], flags[2], flags[3], flags[4]))
        }
        assertEquals(1, PrivacyAutomationPolicy.boundedDelay(Int.MIN_VALUE))
        assertEquals(300, PrivacyAutomationPolicy.boundedDelay(Int.MAX_VALUE))
        assertEquals(10, PrivacyAutomationPolicy.boundedDelay(10))
    }

    @Test fun screenOffRetainsStableForegroundAcrossObserverTeardownOnlyBriefly() {
        val evidence = ScreenOffForegroundEvidence()
        evidence.observe("10:one.app", true, 100, 2)
        // A stable foreground can remain unchanged for hours while its event subscription is healthy.
        assertEquals("10:one.app", evidence.atScreenOff(false, true, 1_000_000, 2))
        evidence.observe(null, false, 1_000_000, 2)
        assertEquals("10:one.app", evidence.atScreenOff(false, false, 1_000_250, 2))
        assertNull(evidence.atScreenOff(false, false, 1_005_001, 2))
    }

    @Test fun repeatedScreenOffNullsCannotExtendAnOldForegroundReceipt() {
        val evidence = ScreenOffForegroundEvidence()
        evidence.observe("one.app", true, 1, 1)
        evidence.observe(null, false, 100, 1)
        evidence.observe(null, false, 4_000, 1)
        assertNull(evidence.atScreenOff(false, false, 5_101, 1))
    }

    @Test fun liveUnknownOrAChangedWatcherInvalidatesScreenOffEvidence() {
        val evidence = ScreenOffForegroundEvidence()
        evidence.observe("one.app", true, 1, 1)
        assertNull(evidence.atScreenOff(false, true, 100, 2))
        evidence.observe(null, true, 200, 1)
        evidence.observe(null, false, 300, 1)
        assertNull(evidence.atScreenOff(false, false, 350, 1))
        evidence.observe("two.app", true, 400, 1)
        assertNull(evidence.atScreenOff(true, true, 450, 1))
    }

    @Test fun importedRefreezeDelaysRejectCoercionAndUnboundedValues() {
        assertEquals(1, PrivacyAutomationPolicy.validatedDelay(1))
        assertEquals(300, PrivacyAutomationPolicy.validatedDelay(300L))
        for (invalid in listOf(null, "10", true, 0, 301, -1, 1.5, Double.NaN, Double.POSITIVE_INFINITY, Long.MAX_VALUE)) {
            assertTrue("Rejected $invalid", runCatching { PrivacyAutomationPolicy.validatedDelay(invalid) }.isFailure)
        }
    }
}
