package com.aistra.hail.ui.firewall

import android.app.ActivityManager
import android.content.ComponentName
import android.content.Context
import android.content.SharedPreferences
import android.os.SystemClock
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.SdkSuppress
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.Until
import com.aistra.hail.firewall.FirewallMode
import com.aistra.hail.firewall.WorkingMode
import com.aistra.hail.firewall.daemon.PersistentDaemonManager
import com.aistra.hail.firewall.firewall.PerUidFirewall
import com.aistra.hail.firewall.services.FirewallControlService
import com.aistra.hail.firewall.services.FirewallTileService
import com.aistra.hail.firewall.ui.FirewallOperations
import com.aistra.hail.firewall.ui.MainActivity as FirewallEntry
import com.aistra.hail.firewall.utils.FirewallControlTrace
import com.aistra.hail.firewall.utils.FirewallReconciler
import com.aistra.hail.firewall.utils.FirewallUtils
import com.aistra.hail.firewall.utils.FreezeFirewall
import com.aistra.hail.firewall.utils.ManualFirewallState
import com.aistra.hail.firewall.R as FirewallR
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.withLock
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/** Real SystemUI binding, rendered tile taps and shade lifecycle; no direct dispatcher calls. */
@RunWith(AndroidJUnit4::class)
@SdkSuppress(minSdkVersion = 30)
class FirewallTileEntryTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val device = UiDevice.getInstance(instrumentation)
    private val prefs = context.getSharedPreferences(FirewallEntry.PREF_NAME, Context.MODE_PRIVATE)
    private val target = "com.aistra.hail.testfixture.network"
    private val tileLabel = By.pkg("com.android.systemui").text(context.getString(FirewallR.string.hail_fw_manual_firewall))

    @Test fun quickSettingsClicksSurviveShadeDismissalAndKeepOfflineIntent() {
        assumeTrue("Tile fixtures require a disposable CI emulator",
            InstrumentationRegistry.getArguments().getString("hailCiFixtures") == "true")
        assertEquals("The device must support real Quick Settings tiles", "true",
            device.executeShellCommand("cmd statusbar check-support").trim())
        assertFalse("This test must not replace an existing daemon", PersistentDaemonManager(context).isDaemonRunning())
        assertFalse("The fixture must not replace active manual protection", ManualFirewallState.intent(prefs))
        assertTrue("The fixture must not replace automatic protection", FreezeFirewall.tracked(context).isEmpty())
        assertFalse("The fixture must not replace existing ownership", runBlocking { PerUidFirewall.hasRecoveryState(context) })
        awaitCondition("Previous control work has completed") {
            !FirewallOperations.state.value.busy && !FirewallReconciler.isRunning && !controllerRunning()
        }
        val original = prefs.all.toMap()
        try {
            runBlocking {
                FirewallUtils.stateLock.withLock {
                    prefs.edit().clear().putString(FirewallEntry.KEY_WORKING_MODE, WorkingMode.LADB.name)
                        .putString(FirewallEntry.KEY_FIREWALL_MODE, FirewallMode.ADAPTIVE.name)
                        .putBoolean(FirewallEntry.KEY_FIREWALL_ENABLED, false)
                        .putStringSet(FirewallEntry.KEY_SELECTED_APPS, setOf(target)).commit()
                    ManualFirewallState.initialize(context, prefs)
                    ManualFirewallState.recordRequest(prefs, setOf(target), emptySet(), intent = true, replace = true)
                    // Lost backend access can leave the last enabled flag set while readback is pending.
                    prefs.edit().putBoolean(FirewallEntry.KEY_FIREWALL_ENABLED, true)
                        .putLong(FirewallEntry.KEY_FIREWALL_SAVED_ELAPSED, SystemClock.elapsedRealtime())
                        .putStringSet(FirewallEntry.KEY_ACTIVE_PACKAGES, setOf(target)).commit()
                }
            }
            assertFalse("The real selected backend is unavailable", FirewallUtils.checkBackendReady(context, showToast = false))
            withSystemTile {
                openTile(FirewallR.string.hail_fw_control_failed)
                withMutationBlocked {
                    clickTile()
                    awaitCondition("The actual TileService accepts the tap while firewall work is blocked") {
                        trace("STARTED").size == 1 && FirewallOperations.state.value.busy
                    }
                    assertFalse("The OFF request is durable before waiting for backend work", ManualFirewallState.intent(prefs))
                    awaitCondition("Android runs the accepted tile command in a foreground service") { controllerForeground() }
                    awaitTileStatus(FirewallR.string.hail_fw_control_updating)
                    collapseShade()
                    // Outlast AOSP's 30-second tile-service unbind delay while work is still blocked.
                    SystemClock.sleep(31_000)
                    assertTrue("The command remains foreground after the tile is no longer visible", controllerForeground())
                    assertTrue("The lock still prevents speculative completion", trace("COMPLETED").isEmpty())
                    assertFalse("Shade teardown must not lose the accepted OFF intent", ManualFirewallState.intent(prefs))
                }
                awaitCompleted(1)
                assertOfflineStop()
                assertTrue("Cleanup pending must not be mistaken for a confirmed backend stop",
                    FirewallUtils.loadFirewallEnabled(prefs))
                openTile(FirewallR.string.hail_fw_control_cleanup_pending)

                // Both taps cross SystemUI while the first operation is still waiting for the lock.
                withMutationBlocked {
                    clickTile()
                    awaitCondition("The first rapid tap reaches the tile service") { trace("QUEUED").size == 2 }
                    assertTrue("A second tap admits ON before backend work can run", ManualFirewallState.intent(prefs))
                    clickTile()
                    awaitCondition("A busy tile accepts the second rapid tap") { trace("QUEUED").size == 3 }
                    assertFalse("The latest rapid tap immediately admits OFF", ManualFirewallState.intent(prefs))
                    collapseShade()
                }
                awaitCompleted(3)
                assertEquals("Every real tap inverts durable intent in order, including unavailable cleanup",
                    listOf(false, true, false), trace("QUEUED").map { it.getBoolean("requestedEnabled") })
                assertEquals("Execution preserves each admitted direction",
                    listOf(false, true, false), trace("STARTED").map { it.getBoolean("requestedEnabled") })
                assertTrue("The trace retains the original gesture instead of relabeling it an explicit setter",
                    trace("QUEUED").all { it.getString("action") == "TOGGLE" })
                assertFalse("The last completion observes the latest OFF intent", trace("COMPLETED").last().getBoolean("manualIntent"))
                assertOfflineStop()
                openTile(FirewallR.string.hail_fw_control_cleanup_pending)
                assertEquals("Toggling must preserve the selected apps", setOf(target),
                    prefs.getStringSet(FirewallEntry.KEY_SELECTED_APPS, emptySet()))
            }
        } finally {
            // Leave the backend unavailable until accepted controls and recovery have drained.
            awaitCondition("Tile work finishes before fixture cleanup") {
                !FirewallOperations.state.value.busy && !controllerRunning()
            }
            runBlocking {
                FirewallUtils.stateLock.withLock {
                    prefs.edit().clear().putString(FirewallEntry.KEY_WORKING_MODE, WorkingMode.LADB.name)
                        .putBoolean(ManualFirewallState.KEY_INTENT, false).commit()
                }
            }
            awaitCondition("No queued recovery may follow the restored backend") { !FirewallReconciler.isRunning }
            runBlocking { FirewallUtils.stateLock.withLock { restorePreferences(original) } }
        }
    }

    private fun withMutationBlocked(action: () -> Unit) {
        runBlocking { FirewallUtils.stateLock.lock() }
        try { action() } finally { FirewallUtils.stateLock.unlock() }
    }

    private fun withSystemTile(action: () -> Unit) {
        val component = ComponentName(context, FirewallTileService::class.java).flattenToString()
        val spec = "custom($component)"
        // Android 14+ restricts direct app reads of this key, including instrumentation targets.
        val original = device.executeShellCommand("settings get secure sysui_qs_tiles")
            .trimEnd('\r', '\n').takeUnless { it == "null" }
        val originalTiles = original?.split(',').orEmpty()
        try {
            device.executeShellCommand("cmd statusbar add-tile $component")
            // Put the tile on the first page without depending on the emulator's default tile count.
            setTiles((listOf(spec) + (original?.split(',') ?: listOf("default")).filter { it != spec }).joinToString(","))
            action()
        } catch (failure: Throwable) {
            captureFailure()
            throw failure
        } finally {
            try {
                collapseShade()
            } finally {
                try {
                    if (spec !in originalTiles) device.executeShellCommand("cmd statusbar remove-tile $component")
                } finally {
                    setTiles(original)
                }
            }
        }
    }

    private fun setTiles(value: String?) {
        val command = if (value == null) "settings delete secure sysui_qs_tiles"
            else "settings put secure sysui_qs_tiles '${value.replace("'", "'\\''")}'"
        device.executeShellCommand(command)
    }

    private fun openTile(status: Int) {
        assertTrue("SystemUI opens Quick Settings", device.openQuickSettings())
        assertTrue("SystemUI shows the installed Hail tile", device.wait(Until.hasObject(tileLabel), 12_000))
        awaitTileStatus(status)
    }

    private fun clickTile() {
        requireNotNull(device.wait(Until.findObject(tileLabel), 12_000)) { "The real Hail tile disappeared" }.click()
    }

    private fun collapseShade() {
        device.executeShellCommand("cmd statusbar collapse")
        assertTrue("SystemUI dismisses the tile before firewall work resumes", device.wait(Until.gone(tileLabel), 5_000))
    }

    private fun awaitTileStatus(id: Int) {
        val status = context.getString(id)
        awaitCondition("The actual SystemUI tile renders: $status") {
            device.hasObject(By.pkg("com.android.systemui").text(status)) ||
                device.hasObject(By.pkg("com.android.systemui").descContains(status))
        }
    }

    private fun trace(phase: String): List<JSONObject> {
        val entries = FirewallControlTrace.snapshot(prefs)
        return (0 until entries.length()).map(entries::getJSONObject).filter {
            it.getString("source") == "QUICK_SETTINGS" && it.getString("phase") == phase
        }
    }

    private fun awaitCompleted(count: Int) {
        awaitCondition("All $count actual tile requests finish after shade dismissal") {
            trace("COMPLETED").size == count && !FirewallOperations.state.value.busy
        }
        awaitCondition("The temporary foreground controller stops after its queue drains") { !controllerRunning() }
    }

    @Suppress("DEPRECATION")
    private fun controllerState() = context.getSystemService(ActivityManager::class.java)
        .getRunningServices(Int.MAX_VALUE).singleOrNull { it.service.className == FirewallControlService::class.java.name }

    private fun controllerForeground() = controllerState()?.foreground == true
    private fun controllerRunning() = controllerState() != null

    private fun assertOfflineStop() {
        assertFalse("Backend unavailability must preserve the user's OFF request", ManualFirewallState.intent(prefs))
        assertTrue(ManualFirewallState.requestedKeys(prefs).isEmpty())
        assertTrue(ManualFirewallState.pendingBlocks(prefs).isEmpty())
        assertEquals(setOf(target), ManualFirewallState.pendingAllows(prefs))
        assertEquals("DISABLE", ManualFirewallState.pendingChain(prefs))
    }

    private fun awaitCondition(message: String, predicate: () -> Boolean) {
        val deadline = SystemClock.elapsedRealtime() + 12_000
        while (SystemClock.elapsedRealtime() < deadline) {
            if (predicate()) return
            SystemClock.sleep(50)
        }
        assertTrue(message, predicate())
    }

    private fun captureFailure() {
        runCatching {
            val folder = requireNotNull(context.getExternalFilesDir("verification")).apply { mkdirs() }
            val name = "firewall-tile-${SystemClock.elapsedRealtime()}"
            runCatching { device.dumpWindowHierarchy(File(folder, "$name.xml")) }
            runCatching { device.takeScreenshot(File(folder, "$name.png")) }
            File(folder, "$name.json").writeText(FirewallControlTrace.snapshot(prefs).toString(2))
        }
    }

    private fun restorePreferences(values: Map<String, *>) {
        prefs.edit().clear().apply {
            for ((key, value) in values) when (value) {
                is Boolean -> putBoolean(key, value)
                is String -> putString(key, value)
                is Int -> putInt(key, value)
                is Long -> putLong(key, value)
                is Float -> putFloat(key, value)
                is Set<*> -> putStringSet(key, value.filterIsInstance<String>().toSet())
            }
        }.commit()
    }
}
