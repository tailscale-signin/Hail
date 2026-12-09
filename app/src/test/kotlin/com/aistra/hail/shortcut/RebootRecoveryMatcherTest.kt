package com.aistra.hail.shortcut

import org.junit.Assert.*
import org.junit.Test

class RebootRecoveryMatcherTest {
    private val spec = RebootRecoverySpec("example.target", setOf("Target suspended by Shell"), "Open app")

    @Test fun matchesOnlyTheExactTargetAndNativeAction() {
        assertTrue(RebootRecoveryMatcher.matches(spec, "Target suspended by Shell", "OPEN APP", true, true, true))
        assertFalse(RebootRecoveryMatcher.matches(spec, "Other suspended by Shell", "Open app", true, true, true))
        assertFalse(RebootRecoveryMatcher.matches(spec, "Target suspended by Admin", "Open app", true, true, true))
        assertFalse(RebootRecoveryMatcher.matches(spec, "Target suspended by Shell", "OK", true, true, true))
        assertFalse(RebootRecoveryMatcher.matches(spec, "Target suspended by Shell", "More details", true, true, true))
        assertFalse(RebootRecoveryMatcher.matches(spec, null, "Open app", true, true, true))
    }

    @Test fun unavailableControlsNeverMatch() {
        assertFalse(RebootRecoveryMatcher.matches(spec, "Target suspended by Shell", "Open app", false, true, true))
        assertFalse(RebootRecoveryMatcher.matches(spec, "Target suspended by Shell", "Open app", true, false, true))
        assertFalse(RebootRecoveryMatcher.matches(spec, "Target suspended by Shell", "Open app", true, true, false))
    }
}
