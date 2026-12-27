package com.aistra.hail.firewall.ui

import com.aistra.hail.firewall.model.AppInfo
import org.junit.Assert.assertEquals
import org.junit.Test

class AppSelectionEditsTest {
    @Test fun partialProfileScanDoesNotDiscardAnUnreachableProfilesRules() {
        val installed = setOf("com.primary", "10:com.present")
        val saved = setOf("com.primary", "com.gone", "10:com.present", "10:com.gone", "11:com.unreachable")
        val kept = saved.filterTo(linkedSetOf()) { AppSelectionEdits.retainAfterScan(it, installed, setOf(10)) }
        assertEquals(installed + "11:com.unreachable", kept)
        assertEquals(true, AppSelectionEdits.retainAfterScan("10:com.paused", installed, emptySet()))
    }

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

    @Test fun zeroMatchesNeverSelectEveryPackage() {
        val inventory = listOf(AppInfo("Browser", "com.browser", uid = 10101))
        assertEquals(emptyList<AppInfo>(), AppSelectionEdits.bulkChoices(inventory, emptyList(), narrowed = true))
        assertEquals(inventory, AppSelectionEdits.bulkChoices(inventory, inventory, narrowed = false))
    }

    @Test fun aFilteredConfirmationTargetsOnlyTheVisibleMatchingPackages() {
        val match = AppInfo("Work", "com.chat", userId = 10, uid = 1010001)
        val inventory = listOf(match, match.copy(userId = 0, uid = 10001))
        assertEquals(listOf(match), AppSelectionEdits.bulkChoices(inventory, listOf(match), narrowed = true))
    }

    @Test fun refreshUsesCurrentSelectionsFavoritesAndModesWithNewInventoryMetadata() {
        val personal = AppInfo("Renamed", "com.chat", uid = 10010, isSelected = true,
            isFavorite = true, appFirewallMode = 2, installTime = 1200L)
        val work = AppInfo("Work", "com.chat", userId = 10, uid = 1010010)
        val refreshed = AppSelectionEdits.withChoices(listOf(personal, work), selected = setOf(work.key),
            favorites = setOf(work.key), modes = mapOf(work.key to 1))
        assertEquals(personal.copy(isSelected = false, isFavorite = false, appFirewallMode = 0), refreshed[0])
        assertEquals(work.copy(isSelected = true, isFavorite = true, appFirewallMode = 1), refreshed[1])
    }

    @Test fun pruningAnInvalidAppPreservesPausedProfilesAndNewTrackerRules() {
        val persisted = setOf("com.offline", "10:com.chat", "com.tracker")
        assertEquals(setOf("10:com.chat", "com.tracker"),
            AppSelectionEdits.merge(persisted, emptySet(), setOf("com.offline")))
    }
}
