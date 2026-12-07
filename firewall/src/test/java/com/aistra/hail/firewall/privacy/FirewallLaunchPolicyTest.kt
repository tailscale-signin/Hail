package com.aistra.hail.firewall.privacy

import com.aistra.hail.firewall.FirewallMode
import com.aistra.hail.firewall.firewall.FirewallTargets
import org.junit.Assert.*
import org.junit.Test

class FirewallLaunchPolicyTest {
    private val app = "com.example.one"

    @Test fun onlyAlwaysAllNetworkPoliciesAreToastCandidates() {
        for (mode in listOf(FirewallMode.DEFAULT, FirewallMode.ADAPTIVE, FirewallMode.WHITELIST,
                FirewallMode.HYBRID)) {
            assertTrue(mode.name, FirewallLaunchPolicy.hasUnconditionalScope(mode.name, "{}", app, false))
            assertTrue(mode.name, FirewallLaunchPolicy.hasUnconditionalScope(mode.name, "{\"$app\":0}", app, false))
        }
    }

    @Test fun conditionalGlobalPoliciesStaySilentEvenWhileADenyIsEffective() {
        for (mode in listOf(FirewallMode.SMART_FOREGROUND, FirewallMode.SCREEN_LOCK_MODE,
                FirewallMode.FOCUS_TRACKER)) {
            val candidate = FirewallLaunchPolicy.hasUnconditionalScope(mode.name, "{}", app, false)
            assertFalse(mode.name, FirewallLaunchPolicy.mayShow(true, true, candidate, true, true, true))
        }
    }

    @Test fun thisAppsConditionalChoiceCannotBeOverriddenByStrongerOwnerEvidence() {
        for (appMode in listOf(FirewallTargets.APP_MODE_SMART_FOREGROUND, FirewallTargets.APP_MODE_SCREEN_LOCK)) {
            for (mode in listOf(FirewallMode.DEFAULT, FirewallMode.HYBRID)) {
                val candidate = FirewallLaunchPolicy.hasUnconditionalScope(mode.name,
                    "{\"$app\":$appMode,\"com.example.alwaysSibling\":0}", app, false)
                assertFalse("${mode.name}:$appMode",
                    FirewallLaunchPolicy.mayShow(true, true, candidate, true, true, true))
            }
        }
    }

    @Test fun meteredOnlyPoliciesNeverUseTheBlanketToast() {
        for (mode in FirewallMode.entries) {
            assertFalse(mode.name, FirewallLaunchPolicy.hasUnconditionalScope(mode.name, "{}", app, true))
        }
    }

    @Test fun unknownOrMalformedPolicyNeverDefaultsToAnAlwaysClaim() {
        for (mode in listOf(null, "", "UNKNOWN", "default")) {
            assertFalse(FirewallLaunchPolicy.hasUnconditionalScope(mode, "{}", app, false))
        }
        for (json in listOf(null, "", "{", "[]", "{\"$app\":null}", "{\"$app\":\"0\"}",
                "{\"$app\":false}", "{\"$app\":-1}", "{\"$app\":3}", "{\"$app\":0.5}")) {
            assertFalse(json, FirewallLaunchPolicy.hasUnconditionalScope(FirewallMode.HYBRID.name, json, app, false))
        }
    }

    @Test fun unrelatedConditionalAppsDoNotSuppressAnAlwaysAppsToast() {
        assertTrue(FirewallLaunchPolicy.hasUnconditionalScope(FirewallMode.HYBRID.name,
            "{\"com.example.two\":1,\"10:$app\":2,\"com.example.unknown\":99}", app, false))
        assertFalse(FirewallLaunchPolicy.hasUnconditionalScope(FirewallMode.HYBRID.name,
            "{\"$app\":0,\"10:$app\":2}", "10:$app", false))
    }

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

    @Test fun repeatedShortcutLaunchesRespectTheFullMinuteWithoutAnExternalWatcher() {
        val policy = FirewallLaunchPolicy()
        val first = policy.launched(app)
        assertTrue(policy.takeForDisplay(first, 1_000))
        val reopened = policy.launched(app)
        assertFalse(policy.isCurrent(first))
        assertFalse(policy.takeForDisplay(reopened, 5_000))
        assertFalse(policy.takeForDisplay(reopened, 60_999))
        assertTrue(policy.takeForDisplay(policy.launched(app), 61_000))
    }

    @Test fun switchingBetweenAppsDoesNotResetEitherCooldown() {
        val policy = FirewallLaunchPolicy()
        assertTrue(policy.takeForDisplay(policy.launched(app), 1_000))
        assertTrue(policy.takeForDisplay(policy.launched("com.example.two"), 2_000))
        assertFalse(policy.takeForDisplay(policy.launched(app), 3_000))
        assertFalse(policy.takeForDisplay(policy.launched("com.example.two"), 61_999))
        assertTrue(policy.takeForDisplay(policy.launched(app), 62_000))
        assertTrue(policy.takeForDisplay(policy.launched("com.example.two"), 62_000))
    }

    @Test fun optingOutAndScreenOffCannotBypassAnExistingCooldown() {
        val policy = FirewallLaunchPolicy()
        assertTrue(policy.takeForDisplay(policy.launched(app), 1_000))
        policy.observe(null)
        policy.reset()
        assertFalse(policy.takeForDisplay(policy.launched(app), 10_000))
        assertTrue(policy.takeForDisplay(policy.launched(app), 61_000))
    }

    @Test fun profilesHaveIndependentCooldownsAndHomePackagesAreAlwaysExcluded() {
        val policy = FirewallLaunchPolicy()
        assertTrue(policy.takeForDisplay(policy.launched(app), 1_000))
        assertTrue(policy.takeForDisplay(policy.launched("10:$app"), 2_000))
        val homes = setOf("com.asus.launcher", "com.example.customhome")
        assertFalse(FirewallLaunchPolicy.isNonLauncher("com.asus.launcher", homes))
        assertFalse(FirewallLaunchPolicy.isNonLauncher("10:com.example.customhome", homes))
        assertTrue(FirewallLaunchPolicy.isNonLauncher("com.example.launchername", homes))
        assertFalse(FirewallLaunchPolicy.isNonLauncher(app, null))
    }

    @Test fun preliminaryEligibilityDoesNotConsumeCooldown() {
        val policy = FirewallLaunchPolicy()
        val ticket = policy.launched(app)
        assertTrue(policy.canDisplay(ticket, 1_000))
        assertTrue(policy.canDisplay(ticket, 1_001))
        assertTrue(policy.takeForDisplay(ticket, 1_002))
        assertFalse(policy.canDisplay(ticket, 61_002)) // Same launch, no periodic toast.
        assertTrue(policy.canDisplay(policy.launched(app), 61_002))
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
