package com.aistra.hail.firewall.utils

import org.junit.Assert.*
import org.junit.Test

class TimedFirewallPausePolicyTest {
    private val record = TimedFirewallPausePolicy.Record("com.example.app", 10042, "installation", "policy", 100, 60_100, 7,
        TimedFirewallPausePolicy.Phase.PAUSED)

    private fun action(value: TimedFirewallPausePolicy.Record = record, boot: Int = 7, now: Long = 1_000,
        policy: String = "policy", installation: String? = "installation", force: Boolean = false) =
        TimedFirewallPausePolicy.action(value, boot, now, policy, installation, force)

    @Test fun onlyExpiryOrExplicitResumeRestoresUnchangedPause() {
        assertEquals(TimedFirewallPausePolicy.Action.KEEP_PAUSED, action())
        assertEquals(TimedFirewallPausePolicy.Action.RESTORE, action(now = 60_100))
        assertEquals(TimedFirewallPausePolicy.Action.RESTORE, action(force = true))
        assertEquals(59_100L, record.remaining(7, 1_000))
    }

    @Test fun rebootAndMonotonicRollbackEndTheOldLease() {
        assertEquals(TimedFirewallPausePolicy.Action.RESTORE, action(boot = 8))
        assertEquals(TimedFirewallPausePolicy.Action.RESTORE, action(now = 99))
        assertEquals(0L, record.remaining(8, 1_000))
    }

    @Test fun uidOrInstallReplacementNeverReceivesOldRestoration() {
        assertEquals(TimedFirewallPausePolicy.Action.IDENTITY_CHANGED, action(now = 70_000, installation = "new-installation"))
        assertEquals(TimedFirewallPausePolicy.Action.IDENTITY_CHANGED, action(force = true, installation = "new-uid"))
    }

    @Test fun missingIdentityRetainsDebtAndNeverTreatsItAsAbsence() {
        assertEquals(TimedFirewallPausePolicy.Action.WAIT_FOR_IDENTITY, action(now = 70_000, installation = null))
        assertEquals(TimedFirewallPausePolicy.Action.WAIT_FOR_IDENTITY, action(force = true, installation = null))
    }

    @Test fun laterPolicyWinsOverExpiryAndExplicitResumeOfOldLease() {
        assertEquals(TimedFirewallPausePolicy.Action.POLICY_CHANGED, action(now = 70_000, policy = "new-scope"))
        assertEquals(TimedFirewallPausePolicy.Action.POLICY_CHANGED, action(force = true, policy = "new-profile"))
    }

    @Test fun interruptedPhasesResumeOnlyTheirExistingIntent() {
        assertEquals(TimedFirewallPausePolicy.Action.FINISH_PAUSE, action(record.copy(phase = TimedFirewallPausePolicy.Phase.PAUSING)))
        assertEquals(TimedFirewallPausePolicy.Action.RESTORE, action(record.copy(phase = TimedFirewallPausePolicy.Phase.RESTORING)))
        assertEquals(TimedFirewallPausePolicy.Action.RESTORE, action(record.copy(phase = TimedFirewallPausePolicy.Phase.PAUSING), now = 70_000))
    }

    @Test fun strongerManualAutomaticAndLockdownOwnersKeepSharedUidDeny() {
        val aliases = setOf("com.example.app", "com.example.sibling")
        assertFalse(TimedFirewallPausePolicy.mayRelease(aliases, setOf("com.example.sibling"), emptySet()))
        assertFalse(TimedFirewallPausePolicy.mayRelease(aliases, emptySet(), setOf("com.example.app")))
        assertFalse(TimedFirewallPausePolicy.mayRelease(aliases, emptySet(), setOf("com.example.sibling")))
        assertTrue(TimedFirewallPausePolicy.mayRelease(aliases, setOf("com.unrelated.app"), emptySet()))
        assertFalse(TimedFirewallPausePolicy.mayRelease(emptySet(), emptySet(), emptySet()))
    }

    @Test fun delayedPhaseCompletionCannotResurrectCancelledOrReplacedLease() {
        assertTrue(TimedFirewallPausePolicy.sameRequest(record.copy(phase = TimedFirewallPausePolicy.Phase.RESTORING), record))
        assertFalse(TimedFirewallPausePolicy.sameRequest(null, record))
        assertFalse(TimedFirewallPausePolicy.sameRequest(record.copy(installation = "replacement"), record))
        assertFalse(TimedFirewallPausePolicy.sameRequest(record.copy(createdElapsed = 200, expiresElapsed = 60_200), record))
        assertFalse(TimedFirewallPausePolicy.sameRequest(record.copy(policy = "new-owner-policy"), record))
    }
}
