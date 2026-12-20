package com.aistra.hail.ui.apps

import android.content.pm.ApplicationInfo
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.aistra.hail.app.AppInfo
import com.aistra.hail.ui.home.HomeRow
import com.aistra.hail.ui.home.PagerAdapter
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class RowPayloadTest {
    private fun application(path: String = "/data/app/example/base.apk") = ApplicationInfo().apply {
        packageName = "example.app"
        sourceDir = path
    }

    @Test fun selectionAndFrozenStateUsePartialBindsButNewIconNeedsFullBind() {
        val row = InstalledRow(application(), "Example", false, true, false, true, 0)
        assertEquals(AppsAdapter.Changes(true, false), AppsAdapter.DIFF.getChangePayload(row, row.copy(checked = true)))
        assertEquals(AppsAdapter.Changes(false, true), AppsAdapter.DIFF.getChangePayload(row, row.copy(frozen = true)))
        assertNull(AppsAdapter.DIFF.getChangePayload(row, row.copy(iconVersion = 1)))
        val replacement = row.copy(info = application("/data/app/updated/base.apk"))
        assertFalse(AppsAdapter.DIFF.areContentsTheSame(row, replacement))
        assertNull(AppsAdapter.DIFF.getChangePayload(row, replacement))
    }

    @Test fun batteryConfirmationAndPauseRebindTheBadgeEvenWhenSelectionDoesNotChange() {
        val saved = HomeRow(AppInfo("example.app"), application(), "Example", AppInfo.State.UNFROZEN,
            false, false, false, true, 14f, batteryManaged = true)
        val confirmed = saved.copy(batteryActive = true)
        val badgeOnly = PagerAdapter.Changes(false, false, false, battery = true)
        assertEquals(badgeOnly, PagerAdapter.DIFF.getChangePayload(saved, confirmed))
        assertEquals(badgeOnly, PagerAdapter.DIFF.getChangePayload(confirmed, saved))
        assertEquals(badgeOnly, PagerAdapter.DIFF.getChangePayload(saved, saved.copy(batteryPaused = true)))
        assertEquals(badgeOnly, PagerAdapter.DIFF.getChangePayload(saved, saved.copy(batteryManaged = false)))
    }

    @Test fun firewallBadgeDoesNotReloadAnIconAndMissingAppRecoveryDoes() {
        val row = HomeRow(AppInfo("example.app"), application(), "Example", AppInfo.State.UNFROZEN,
            false, false, false, true, 14f)
        assertEquals(PagerAdapter.Changes(false, false, true),
            PagerAdapter.DIFF.getChangePayload(row, row.copy(firewallBlocked = true)))
        assertEquals(PagerAdapter.Changes(false, false, true),
            PagerAdapter.DIFF.getChangePayload(row, row.copy(firewallPending = true)))
        assertEquals(PagerAdapter.Changes(false, false, true),
            PagerAdapter.DIFF.getChangePayload(row.copy(firewallPending = true), row.copy(firewallBlocked = true)))
        assertEquals(PagerAdapter.Changes(false, true, false),
            PagerAdapter.DIFF.getChangePayload(row, row.copy(selected = true)))
        val missing = row.copy(application = null, state = AppInfo.State.NOT_FOUND)
        assertNull(PagerAdapter.DIFF.getChangePayload(missing, row))
    }
}
