package com.aistra.hail.utils

import android.os.Process
import android.os.SystemClock
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.SdkSuppress
import com.aistra.hail.app.AppInfo
import com.aistra.hail.shortcut.ShortcutPinStaging
import com.aistra.hail.ui.main.MainActivity
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

/** Invoked as two separate instrumentation processes by test-shortcut-staging.sh. */
@RunWith(AndroidJUnit4::class)
@SdkSuppress(minSdkVersion = 30)
class ShortcutPinStagingRestartTest {
    @Test fun preparePendingPinWithFullDynamicQuota() {
        val fixture = ShortcutPinStagingFixture()
        fixture.requireDisposableDevice()
        assertFalse("A previous restart fixture must not be overwritten", fixture.stateFile.exists())
        val original = fixture.captureOriginal()
        fixture.isolate()
        // Intentionally not closed: the host ends this instrumentation and force-stops Hail
        // while the real launcher dialog still owns an unaccepted request.
        val scenario = ActivityScenario.launch(MainActivity::class.java)
        val before = fixture.fillNativeCapacity(scenario)
        val id = "hail-stage-restart-${SystemClock.elapsedRealtime()}"
        val label = "Hail staged restart"
        val state = JSONObject().put("schemaVersion", 1).put("original", original).put("before", before)
            .put("processId", Process.myPid()).put("stagedId", id).put("label", label)
        fixture.stateFile.writeText(state.toString())
        scenario.onActivity { assertTrue(HShortcuts.requestPin(HShortcuts.appPinShortcut(AppInfo("com.android.settings"), id, label))) }
        fixture.awaitApproval(label)
        fixture.assertStaged(id, before)
        assertFalse(fixture.manager.pinnedShortcuts.any { it.id == id })
        fixture.writeEvidence("staging-restart/before.json", JSONObject().put("schemaVersion", 1)
            .put("processId", Process.myPid()).put("phase", "prepared").put("stagedId", id)
            .put("originalDynamicCount", before.length()).put("journalPresent", true).put("dynamicSnapshot", before))
    }

    @Test fun recoverPendingPinAfterProcessRestart() {
        val fixture = ShortcutPinStagingFixture()
        fixture.requireDisposableDevice()
        val state = JSONObject(fixture.stateFile.readText())
        assertEquals(1, state.getInt("schemaVersion"))
        val previousPid = state.getInt("processId")
        assertTrue(previousPid > 0)
        assertNotEquals("Recovery must run in a new actual Android process", previousPid, Process.myPid())
        val id = state.getString("stagedId")
        val before = state.getJSONArray("before")
        // Application/provider startup must not consume an unapproved launcher request.
        fixture.assertStaged(id, before)
        assertFalse(fixture.manager.pinnedShortcuts.any { it.id == id })
        try {
            ActivityScenario.launch(MainActivity::class.java).use {
                fixture.waitFor("Foreground recovery must restore the durable reserved slot") {
                    ShortcutPinStaging.pendingShortcutId(fixture.context) == null
                }
                val after = fixture.assertRestored(before)
                assertFalse("Recovery must never approve the old request", fixture.manager.pinnedShortcuts.any { pin -> pin.id == id })
                fixture.writeEvidence("staging-restart/after.json", JSONObject().put("schemaVersion", 1)
                    .put("processId", Process.myPid()).put("previousProcessId", previousPid).put("phase", "recovered")
                    .put("stagedId", id).put("restoredDynamicCount", after.length())
                    .put("metadataRestored", true).put("iconPixelsRestored", true).put("journalRemoved", true)
                    .put("dynamicSnapshot", after))
            }
        } finally {
            fixture.restoreOriginal(state.getJSONObject("original"))
            fixture.stateFile.delete()
        }
    }
}
