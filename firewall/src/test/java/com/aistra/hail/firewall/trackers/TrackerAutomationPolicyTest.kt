package com.aistra.hail.firewall.trackers

import com.aistra.hail.firewall.FirewallMode
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TrackerAutomationPolicyTest {
    private fun eligible(optedIn: Boolean = true, automaticScanning: Boolean = true,
        complete: Boolean = true, changed: Boolean = true, excluded: Boolean = false,
        categories: Set<TrackerCategory> = setOf(TrackerCategory.ANALYTICS),
        configured: Set<TrackerCategory> = setOf(TrackerCategory.ANALYTICS),
        intent: Boolean = true, enabled: Boolean = true, pendingProfile: Boolean = false,
        mode: FirewallMode = FirewallMode.DEFAULT, uid: Int = 10_123,
        isSystem: Boolean = false, singlePackageUid: Boolean = true) =
        TrackerAutomationPolicy.eligible(optedIn, automaticScanning, complete, changed, excluded,
            categories, configured, intent, enabled, pendingProfile, mode, uid, 10_456, isSystem, singlePackageUid)

    @Test fun newMatchingAppExtendsOnlyAnActiveOptedInDenyList() {
        assertTrue(eligible())
        assertTrue(eligible(mode = FirewallMode.HYBRID))
        assertTrue(eligible(uid = 1_010_123))
        assertFalse(eligible(optedIn = false))
        assertFalse(eligible(automaticScanning = false))
        assertFalse(eligible(changed = false))
        assertFalse(eligible(complete = false))
        assertFalse(eligible(categories = emptySet()))
        assertFalse(eligible(configured = setOf(TrackerCategory.ADVERTISING)))
    }

    @Test fun explicitOffExceptionsAndProfileSemanticsAlwaysWin() {
        assertFalse(eligible(intent = false))
        assertFalse(eligible(enabled = false))
        assertFalse(eligible(excluded = true))
        assertFalse(eligible(pendingProfile = true))
        assertFalse(eligible(mode = FirewallMode.WHITELIST))
        assertFalse(eligible(mode = FirewallMode.FOCUS_TRACKER))
    }

    @Test fun unknownSystemSharedAndOwnUidsCannotBecomeImplicitTargets() {
        assertFalse(eligible(uid = -1))
        assertFalse(eligible(uid = 1_000))
        assertFalse(eligible(uid = 1_001_000))
        assertFalse(eligible(uid = 10_456))
        assertFalse(eligible(isSystem = true))
        assertFalse(eligible(singlePackageUid = false))
    }
}
