package com.aistra.hail.firewall.privacy

import org.junit.Assert.*
import org.junit.Test

class FirewallLaunchPolicyTest {
    @Test fun duplicateCallbacksDoNotRepeatAToast() {
        val policy = FirewallLaunchPolicy()
        val first = policy.observe("com.example.one")!!
        repeat(50) { assertNull(policy.observe("com.example.one")) }
        assertTrue(policy.isCurrent(first))
        assertTrue(policy.takeForDisplay(first, 1_000))
        assertFalse(policy.takeForDisplay(first, 50_000))
    }

    @Test fun leavingAndReturningIsANewLaunchAndInvalidatesLateReadback() {
        val policy = FirewallLaunchPolicy()
        val first = policy.observe("com.example.one")!!
        policy.observe("com.example.two")
        val returned = policy.observe("com.example.one")!!
        assertFalse(policy.isCurrent(first))
        assertTrue(policy.isCurrent(returned))
    }

    @Test fun lockedDeviceOrDisabledPreferenceInvalidatesInFlightWork() {
        val policy = FirewallLaunchPolicy()
        val beforeLock = policy.observe("com.example.one")!!
        assertNull(policy.observe(null))
        assertFalse(policy.isCurrent(beforeLock))
        val beforeDisable = policy.observe("com.example.one")!!
        policy.reset()
        assertFalse(policy.isCurrent(beforeDisable))
    }

    @Test fun everyEvidenceGateIsRequiredAndConfiguredOnlyNeverClaimsProtection() {
        assertTrue(FirewallLaunchPolicy.mayShow(true, true, true, true, true, true))
        for (gate in 0..5) {
            val flags = BooleanArray(6) { it != gate }
            assertFalse(FirewallLaunchPolicy.mayShow(flags[0], flags[1], flags[2], flags[3], flags[4], flags[5]))
        }
    }

    @Test fun optOutOffUnverifiedOrIdleDoesNotKeepAnObserverRunning() {
        assertTrue(FirewallLaunchPolicy.observeExternal(true, true, true, true))
        for (gate in 0..3) {
            val flags = BooleanArray(4) { it != gate }
            assertFalse(FirewallLaunchPolicy.observeExternal(flags[0], flags[1], flags[2], flags[3]))
        }
    }

    @Test fun differentAndroidProfilesNeverShareAToastTicket() {
        val policy = FirewallLaunchPolicy()
        val personal = policy.observe("com.example.one")!!
        val work = policy.observe("10:com.example.one")!!
        assertFalse(policy.isCurrent(personal))
        assertTrue(policy.isCurrent(work))
    }

    @Test fun repeatedShortcutLaunchesWorkWithoutAnExternalWatcher() {
        val policy = FirewallLaunchPolicy()
        val first = policy.launched("com.example.one")
        assertTrue(policy.takeForDisplay(first, 1_000))
        val reopened = policy.launched("com.example.one")
        assertFalse(policy.isCurrent(first))
        assertTrue(policy.takeForDisplay(reopened, 5_000))
    }

    @Test fun simultaneousTaskCallbackAndTrustedLaunchOnlyDisplayOnce() {
        val policy = FirewallLaunchPolicy()
        val observed = policy.observe("com.example.one")!!
        assertTrue(policy.takeForDisplay(observed, 1_000))
        val direct = policy.launched("com.example.one")
        assertNull(policy.observe("com.example.one"))
        assertFalse(policy.takeForDisplay(direct, 1_250))
        policy.observe("com.example.two")
        assertFalse(policy.takeForDisplay(direct, 3_000))
    }

    @Test fun failedVerificationDoesNotConsumeTheNextRealLaunch() {
        val policy = FirewallLaunchPolicy()
        val first = policy.launched("com.example.one")
        // The first attempt had no fresh rule evidence and never requested display.
        assertNull(policy.observe("com.example.one"))
        val next = policy.launched("com.example.one")
        assertFalse(policy.isCurrent(first))
        assertTrue(policy.takeForDisplay(next, 2_000))
    }
}
