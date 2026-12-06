package com.aistra.hail.privacy

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class HailPrivacyPolicyTest {
    @Test fun unlockRequirementRejectsLockedAndUnknownStatesButAllowsVerifiedUnlock() {
        assertFalse(HailPrivacyPolicy.mayLaunch(true, true))
        assertFalse(HailPrivacyPolicy.mayLaunch(true, null))
        assertTrue(HailPrivacyPolicy.mayLaunch(true, false))
        for (locked in listOf(true, false, null)) assertTrue(HailPrivacyPolicy.mayLaunch(false, locked))
    }

    @Test fun recentsPreferenceNeverExposesActionTasksOrTouchesAnotherAppsTask() {
        val pkg = "com.aistra.hail.debug"
        assertTrue(HailPrivacyPolicy.managesRecentsTask(pkg, "com.aistra.hail.ui.main.MainActivity", pkg))
        assertTrue(HailPrivacyPolicy.managesRecentsTask(pkg, "com.aistra.hail.firewall.ui.MainActivity", pkg))
        for (activity in listOf("com.aistra.hail.ui.api.ApiActivity", "com.aistra.hail.ui.api.InternalActionActivity",
            "com.aistra.hail.privacy.PrivacyLockdownActionActivity", null)) {
            assertFalse(HailPrivacyPolicy.managesRecentsTask(pkg, activity, pkg))
        }
        assertFalse(HailPrivacyPolicy.managesRecentsTask("another.app", "com.aistra.hail.ui.main.MainActivity", pkg))
        assertFalse(HailPrivacyPolicy.managesRecentsTask(null, "com.aistra.hail.ui.main.MainActivity", pkg))
    }
}
