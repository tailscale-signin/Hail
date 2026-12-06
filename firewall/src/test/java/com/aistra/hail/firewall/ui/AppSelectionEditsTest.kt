package com.aistra.hail.firewall.ui

import com.aistra.hail.firewall.model.AppInfo
import org.junit.Assert.assertEquals
import org.junit.Test

class AppSelectionEditsTest {
    @Test fun aManualSelectionRetainsAnAutomaticRuleAddedAfterTheUiSnapshot() {
        val saved = setOf("com.existing", "com.new.tracker", "10:com.hidden")
        val staleUi = setOf("com.existing", "com.manual")
        assertEquals(saved + "com.manual", AppSelectionEdits.merge(saved, staleUi, setOf("com.manual")))
    }

    @Test fun deselectingATargetDoesNotRecreateAnUnrelatedRuleRemovedElsewhere() {
        val saved = setOf("com.target", "10:com.target")
        val staleUi = setOf("com.removed", "10:com.target")
        assertEquals(setOf("10:com.target"), AppSelectionEdits.merge(saved, staleUi, setOf("com.target")))
    }

    @Test fun selectingTrackerAppsIncludesSharedUidPackagesButKeepsOtherProfilesSeparate() {
        val tracker = AppInfo("Tracker app", "com.tracker", uid = 10123)
        val shared = AppInfo("Shared ID", "com.shared", uid = 10123)
        val profile = tracker.copy(userId = 10, uid = 1010123)
        val unrelated = AppInfo("Unrelated", "com.other", uid = 10124)
        assertEquals(setOf(tracker.key, shared.key), AppSelectionEdits.targets(
            listOf(tracker, shared, profile, unrelated), listOf(tracker), whitelist = false))
    }

    @Test fun bulkTargetsHonorInternetAndWhitelistSystemUidRestrictions() {
        val system = AppInfo("System", "com.system", uid = 1000)
        val noInternet = AppInfo("Offline", "com.offline", uid = 10123, hasInternet = false)
        val user = AppInfo("User", "com.user", uid = 10124)
        val apps = listOf(system, noInternet, user)
        assertEquals(setOf(user.key), AppSelectionEdits.targets(apps, apps, whitelist = true))
        assertEquals(setOf(system.key, user.key), AppSelectionEdits.targets(apps, apps, whitelist = false))
    }
}
