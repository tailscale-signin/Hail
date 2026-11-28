package com.aistra.hail.utils

import android.content.Intent
import android.os.SystemClock
import androidx.appcompat.content.res.AppCompatResources
import androidx.core.content.pm.ShortcutInfoCompat
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.SdkSuppress
import com.aistra.hail.R
import com.aistra.hail.app.AppInfo
import com.aistra.hail.app.HailApi
import com.aistra.hail.app.HailData
import com.aistra.hail.shortcut.ShortcutPinStaging
import com.aistra.hail.ui.api.InternalActionActivity
import com.aistra.hail.ui.main.MainActivity
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

@RunWith(AndroidJUnit4::class)
@SdkSuppress(minSdkVersion = 30)
class ShortcutPinStagingTest {
    @Test fun manualAppTagAndActionPinsPreserveFullDynamicQuota() = withFixture { fixture, scenario ->
        val before = fixture.fillNativeCapacity(scenario)
        val evidence = JSONArray()
        for (kind in listOf("app", "tag", "global")) {
            val id = "hail-stage-$kind-${SystemClock.elapsedRealtime()}"
            val label = "Hail staged $kind"
            val request = when (kind) {
                "app" -> HailApi.getIntentForPackage(HailApi.ACTION_LAUNCH, "com.android.settings")
                "tag" -> HailApi.getIntentForTag(HailApi.ACTION_FREEZE_TAG, "staging-fixture-tag")
                else -> Intent(HailApi.ACTION_LOCK)
            }
            scenario.onActivity {
                if (kind == "app") HShortcuts.addPinShortcut(AppInfo("com.android.settings"), id, label, request)
                else HShortcuts.addPinShortcut(requireNotNull(AppCompatResources.getDrawable(fixture.context,
                    R.drawable.ic_round_frozen_shortcut)), id, label, request)
            }
            fixture.awaitApproval(label)
            fixture.assertStaged(id, before)
            val staged = fixture.manager.dynamicShortcuts.single { it.id == id }
            val stagedBitmap = fixture.storedBitmap(staged)
            val stagedPixels = try { ShortcutPinStagingFixture.pixelsHash(stagedBitmap) }
                finally { stagedBitmap.recycle() }
            fixture.approveOnce()
            fixture.waitFor("A real pin and complete staging cleanup are required") {
                fixture.manager.pinnedShortcuts.any { it.id == id } &&
                    ShortcutPinStaging.pendingShortcutId(fixture.context) == null
            }
            val pin = fixture.manager.pinnedShortcuts.single { it.id == id }
            assertTrue(pin.isPinned && pin.isEnabled)
            assertEquals(request.action, pin.intent?.action)
            assertEquals(InternalActionActivity::class.java.name, pin.intent?.component?.className)
            assertEquals(request.getStringExtra(HailData.KEY_PACKAGE), pin.intent?.getStringExtra(HailData.KEY_PACKAGE))
            assertEquals(request.getStringExtra(HailData.KEY_TAG), pin.intent?.getStringExtra(HailData.KEY_TAG))
            fixture.assertRestored(before)
            val pinnedBitmap = fixture.storedBitmap(pin)
            try { assertEquals(stagedPixels, ShortcutPinStagingFixture.pixelsHash(pinnedBitmap)) }
                finally { pinnedBitmap.recycle() }
            evidence.put(JSONObject().put("kind", kind).put("id", id).put("dynamicCount", before.length())
                .put("metadataRestored", true).put("iconPixelsRestored", true).put("pinnedIconPixelsPreserved", true))
        }
        fixture.writeEvidence("shortcut-staging-manual.json", JSONObject().put("requests", evidence).put("before", before))
    }

    @Test fun cancelledPinAndStaleRecoveryPreserveFullDynamicQuota() = withFixture { fixture, scenario ->
        val before = fixture.fillNativeCapacity(scenario)
        val staleVersion = ShortcutPinStaging.recoveryVersion()
        val id = "hail-stage-cancel-${SystemClock.elapsedRealtime()}"
        val label = "Hail staged cancel"
        val shortcut = HShortcuts.appPinShortcut(AppInfo("com.android.settings"), id, label)
        scenario.onActivity { assertTrue(HShortcuts.requestPin(shortcut)) }
        fixture.awaitApproval(label)
        fixture.assertStaged(id, before)
        val during = fixture.snapshot()
        assertFalse("A delayed resume from before publication must not remove the live stage",
            ShortcutPinStaging.reconcile(fixture.context, allowUnpinned = true, expectedVersion = staleVersion))
        ShortcutPinStaging.accepted(fixture.context, "00000000-0000-0000-0000-000000000000", id)
        assertEquals(during.toString(), fixture.snapshot().toString())
        fixture.assertStaged(id, before)
        fixture.cancelOnce()
        fixture.waitFor("Native Cancel must restore its slot through the real activity lifecycle") {
            ShortcutPinStaging.pendingShortcutId(fixture.context) == null
        }
        assertFalse(fixture.manager.pinnedShortcuts.any { it.id == id })
        val after = fixture.assertRestored(before)
        fixture.writeEvidence("shortcut-staging-cancel.json", JSONObject().put("stagedId", id)
            .put("staleRecoveryRejected", true).put("oldCallbackIgnored", true)
            .put("before", before).put("after", after).put("unpinned", true))
    }

    @Test fun frameworkRejectedPinRestoresReservedDynamicRecord() = withFixture { fixture, scenario ->
        val before = fixture.fillNativeCapacity(scenario)
        val id = "hail-stage-invalid-${SystemClock.elapsedRealtime()}"
        val base = HShortcuts.appPinShortcut(AppInfo("com.android.settings"), id, "Hail staged invalid")
        // Compat permits an Intent object, but the platform requires a nonempty action.
        // Publication therefore fails after reservation, exercising real rollback rather than a mock.
        val invalid = ShortcutInfoCompat.Builder(base)
            .setIntent(Intent().setClass(fixture.context, InternalActionActivity::class.java)).build()
        scenario.onActivity { assertFalse("The framework-invalid request must fail closed", HShortcuts.requestPin(invalid)) }
        assertFalse(fixture.manager.pinnedShortcuts.any { it.id == id })
        val after = fixture.assertRestored(before)
        fixture.writeEvidence("shortcut-staging-rejected.json", JSONObject().put("stagedId", id)
            .put("requestAccepted", false).put("before", before).put("after", after))
    }

    @Test fun dynamicCommandsWaitForApprovalAndReplayAfterCancel() = withFixture { fixture, scenario ->
        val before = fixture.fillNativeCapacity(scenario)
        val id = "hail-stage-commands-${SystemClock.elapsedRealtime()}"
        val label = "Hail staged commands"
        val shortcut = HShortcuts.appPinShortcut(AppInfo("com.android.settings"), id, label)
        scenario.onActivity { assertTrue(HShortcuts.requestPin(shortcut)) }
        fixture.awaitApproval(label)
        fixture.assertStaged(id, before)
        val during = fixture.snapshot()
        assertTrue("A user removal must be durably accepted while approval is pending", HShortcuts.removeAllDynamicShortcuts())
        assertTrue("The following user action must retain its order", HShortcuts.addDynamicShortcutAction(HailData.ACTION_LOCK))
        val commands = File(fixture.context.noBackupFilesDir, ShortcutPinStaging.DEFERRED_NAME)
        assertTrue("Accepted deferred commands must survive process loss", commands.isFile)
        assertEquals("Queued writes must not mutate the live approval record", during.toString(), fixture.snapshot().toString())
        fixture.cancelOnce()
        fixture.waitFor("Cancel must recover the slot and replay the user's commands in order") {
            ShortcutPinStaging.pendingShortcutId(fixture.context) == null && !commands.exists() &&
                fixture.manager.dynamicShortcuts.map { it.id } == listOf(HailApi.ACTION_LOCK)
        }
        val result = fixture.manager.dynamicShortcuts.single()
        assertEquals(HailApi.ACTION_LOCK, result.intent?.action)
        assertEquals(InternalActionActivity::class.java.name, result.intent?.component?.className)
        fixture.storedBitmap(result).recycle()
        assertFalse(fixture.manager.pinnedShortcuts.any { it.id == id })
        fixture.writeEvidence("shortcut-staging-deferred.json", JSONObject().put("stagedId", id)
            .put("commandsDurable", true).put("liveStageUnchanged", true).put("commandsReplayedInOrder", true)
            .put("finalDynamicId", result.id))
    }

    private fun withFixture(operation: (ShortcutPinStagingFixture, ActivityScenario<MainActivity>) -> Unit) {
        val fixture = ShortcutPinStagingFixture()
        fixture.requireDisposableDevice()
        val original = fixture.captureOriginal()
        fixture.isolate()
        try {
            ActivityScenario.launch(MainActivity::class.java).use { scenario -> operation(fixture, scenario) }
        } finally {
            fixture.restoreOriginal(original)
        }
    }
}
