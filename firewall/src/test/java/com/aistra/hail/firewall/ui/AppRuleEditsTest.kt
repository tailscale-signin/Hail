package com.aistra.hail.firewall.ui

import com.aistra.hail.firewall.FirewallMode
import com.aistra.hail.firewall.firewall.FirewallTargets
import org.junit.Assert.*
import org.junit.Test

class AppRuleEditsTest {
    @Test fun conversionPreservesEffectivePoliciesForHiddenProfileSelections() {
        val selected = setOf("com.one", "10:com.hidden", "150:com.private")
        for ((global, expected) in mapOf(FirewallMode.SCREEN_LOCK_MODE to 2, FirewallMode.SMART_FOREGROUND to 1)) {
            val plan = AppRuleEdits.plan(global, selected, mapOf("com.remembered" to 2), setOf("com.one"), 0)
            assertEquals(FirewallMode.HYBRID, plan.mode)
            assertEquals(expected, plan.appModes["10:com.hidden"])
            assertEquals(expected, plan.appModes["150:com.private"])
            assertEquals(2, plan.appModes["com.remembered"])
            assertFalse(plan.appModes.containsKey("com.one"))
        }
    }

    @Test fun unconditionalGlobalPoliciesRemainUnconditionalForOtherSelections() {
        for (global in listOf(FirewallMode.DEFAULT, FirewallMode.ADAPTIVE)) {
            val plan = AppRuleEdits.plan(global, setOf("com.one", "10:com.hidden"),
                mapOf("10:com.hidden" to 1), setOf("com.one"), 2)
            assertEquals(FirewallMode.HYBRID, plan.mode)
            assertEquals(mapOf("com.one" to 2), plan.appModes)
        }
    }

    @Test fun editingDoesNotConvertAllowListOrFocusSemantics() {
        for (global in listOf(FirewallMode.WHITELIST, FirewallMode.FOCUS_TRACKER)) {
            val plan = AppRuleEdits.plan(global, setOf("com.one"), mapOf("com.two" to 1), setOf("com.one"), 2)
            assertEquals(global, plan.mode)
            assertEquals(mapOf("com.one" to 2, "com.two" to 1), plan.appModes)
        }
    }

    @Test fun batchEditingPreservesUnrelatedAndDisabledAppSettings() {
        val plan = AppRuleEdits.plan(FirewallMode.HYBRID, setOf("com.one", "com.two"),
            mapOf("com.disabled" to 1, "com.one" to 2), setOf("com.one", "com.two"), 1)
        assertEquals(mapOf("com.one" to 1, "com.two" to 1, "com.disabled" to 1), plan.appModes)
    }

    @Test(expected = IllegalArgumentException::class)
    fun malformedModeCannotAlterSettings() {
        AppRuleEdits.plan(FirewallMode.HYBRID, emptySet(), emptyMap(), setOf("com.one"), 99)
    }
}
