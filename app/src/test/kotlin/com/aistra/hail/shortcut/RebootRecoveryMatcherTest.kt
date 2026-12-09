package com.aistra.hail.shortcut

import org.junit.Assert.*
import org.junit.Test

class RebootRecoveryMatcherTest {
    private val spec = RebootRecoverySpec("example.target", setOf("Target suspended by Shell"), "Open app", "App suspended")

    @Test fun matchesOnlyTheExactTargetAndNativeAction() {
        assertTrue(RebootRecoveryMatcher.matches(spec, "App suspended", "Target suspended by Shell", "OPEN APP", true, true, true))
        assertFalse(RebootRecoveryMatcher.matches(spec, "App suspended", "Other suspended by Shell", "Open app", true, true, true))
        assertFalse(RebootRecoveryMatcher.matches(spec, "App suspended", "Target suspended by Admin", "Open app", true, true, true))
        assertFalse(RebootRecoveryMatcher.matches(spec, "App suspended", "Target suspended by Shell", "OK", true, true, true))
        assertFalse(RebootRecoveryMatcher.matches(spec, "App suspended", "Target suspended by Shell", "More details", true, true, true))
        assertFalse(RebootRecoveryMatcher.matches(spec, "App suspended", null, "Open app", true, true, true))
    }

    @Test fun wrongTitleNeverMatches() {
        assertFalse(RebootRecoveryMatcher.matches(spec, "Permission request", "Target suspended by Shell", "Open app", true, true, true))
        assertFalse(RebootRecoveryMatcher.matches(spec, null, "Target suspended by Shell", "Open app", true, true, true))
    }

    @Test fun onlyFreshSystemActivityOrAospAlertEventCanBeCandidates() {
        val matcher = RebootRecoveryMatcher
        assertTrue(matcher.freshCandidate("android", matcher.ACTIVITY, 12, 11, 101, 100))
        assertTrue(matcher.freshCandidate("android", matcher.ALERT_ACTIVITY_EVENT, 12, 11, 101, 100))
        assertFalse(matcher.freshCandidate("other", matcher.ALERT_ACTIVITY_EVENT, 12, 11, 101, 100))
        assertFalse(matcher.freshCandidate("android", "android.app.AlertDialog", 12, 11, 101, 100))
        assertFalse(matcher.freshCandidate("android", matcher.ALERT_ACTIVITY_EVENT, 11, 11, 101, 100))
        assertFalse(matcher.freshCandidate("android", matcher.ALERT_ACTIVITY_EVENT, 12, 11, 99, 100))
        assertFalse(matcher.freshCandidate("android", matcher.ALERT_ACTIVITY_EVENT, -1, 11, 101, 100))
    }

    @Test fun unavailableControlsNeverMatch() {
        assertFalse(RebootRecoveryMatcher.matches(spec, "App suspended", "Target suspended by Shell", "Open app", false, true, true))
        assertFalse(RebootRecoveryMatcher.matches(spec, "App suspended", "Target suspended by Shell", "Open app", true, false, true))
        assertFalse(RebootRecoveryMatcher.matches(spec, "App suspended", "Target suspended by Shell", "Open app", true, true, false))
    }
}
