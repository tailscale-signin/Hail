package com.aistra.hail.ui.firewall

import android.Manifest
import android.app.Activity
import android.appwidget.AppWidgetHost
import android.appwidget.AppWidgetHostView
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.os.SystemClock
import android.view.View
import android.view.WindowManager
import androidx.preference.PreferenceManager
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.SdkSuppress
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry
import androidx.test.runner.lifecycle.Stage
import androidx.test.uiautomator.UiDevice
import com.aistra.hail.app.HailData
import com.aistra.hail.firewall.security.AppLock
import com.aistra.hail.firewall.WorkingMode
import com.aistra.hail.firewall.FirewallMode
import com.aistra.hail.firewall.daemon.PersistentDaemonManager
import com.aistra.hail.firewall.firewall.PerUidFirewall
import com.aistra.hail.firewall.ui.FirewallOperations
import com.aistra.hail.firewall.ui.FirewallWidgetConfigActivity
import com.aistra.hail.firewall.ui.MainActivity as FirewallEntry
import com.aistra.hail.firewall.ui.ProfileWidgetConfigActivity
import com.aistra.hail.firewall.widgets.FirewallWidgetProvider
import com.aistra.hail.firewall.widgets.ProfileWidgetProvider
import com.aistra.hail.firewall.widgets.WidgetTheme
import com.aistra.hail.firewall.utils.FirewallControlTrace
import com.aistra.hail.firewall.utils.FirewallReconciler
import com.aistra.hail.firewall.utils.FirewallUtils
import com.aistra.hail.firewall.utils.FreezeFirewall
import com.aistra.hail.firewall.utils.ManualFirewallState
import com.aistra.hail.firewall.R as FirewallR
import com.aistra.hail.ui.DeviceUnlock
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.withLock
import org.junit.Assert.*
import org.junit.Assume.assumeFalse
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

/** Real Android component and widget-host boundaries; no biometric success is simulated. */
@RunWith(AndroidJUnit4::class)
@SdkSuppress(minSdkVersion = 30)
class FirewallWidgetEntryTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val device = UiDevice.getInstance(instrumentation)
    private val manager = AppWidgetManager.getInstance(context)
    private val preferences = PreferenceManager.getDefaultSharedPreferences(context)
    private val internalScreens = listOf(FirewallWidgetConfigActivity::class.java, ProfileWidgetConfigActivity::class.java)

    @Test fun widgetConfigurationIsExportedOnlyThroughHostAuthentication() {
        requireFixtures()
        val entry = ComponentName(context, FirewallWidgetConfigEntryActivity::class.java)
        assertTrue(context.packageManager.getActivityInfo(entry, 0).exported)
        for (providerClass in listOf(FirewallWidgetProvider::class.java, ProfileWidgetProvider::class.java)) {
            val provider = ComponentName(context, providerClass)
            val info = requireNotNull(manager.installedProviders.firstOrNull { it.provider == provider })
            assertEquals("Both launcher configuration links must enter through Hail authentication", entry, info.configure)
        }
        assertEquals("The permission test must run from a separate real UID", "2000",
            device.executeShellCommand("id -u").trim())
        for (type in internalScreens) {
            val component = ComponentName(context, type)
            assertFalse(context.packageManager.getActivityInfo(component, 0).exported)
            // UiAutomation's shell transport can discard stderr; observe the real
            // activity boundary instead of depending on an am error-message format.
            assertNoInternalScreen {
                device.executeShellCommand("am start -W -n ${component.flattenToString()} --ei appWidgetId 1")
            }
        }
    }

    @Test fun unboundWidgetIdsCannotReachConfiguration() = withBiometric(false) {
        assertNoInternalScreen {
            for (id in listOf(-1, AppWidgetManager.INVALID_APPWIDGET_ID, Int.MAX_VALUE)) {
                val request = entryIntent(id).putExtra(AppWidgetManager.EXTRA_APPWIDGET_PROVIDER,
                    ComponentName(context, ProfileWidgetProvider::class.java))
                ActivityScenario.launchActivityForResult<FirewallWidgetConfigEntryActivity>(request).use { scenario ->
                    assertEquals(Activity.RESULT_CANCELED, scenario.result.resultCode)
                }
            }
        }
    }

    @Test fun validWidgetStillRequiresHostAuthentication() = withBiometric(true) {
        assumeFalse("This fail-closed fixture requires an emulator without enrolled authentication",
            DeviceUnlock.available(context))
        for (provider in listOf(FirewallWidgetProvider::class.java, ProfileWidgetProvider::class.java)) {
            withBoundWidget(provider) { id ->
                assertNoInternalScreen {
                    ActivityScenario.launchActivityForResult<FirewallWidgetConfigEntryActivity>(entryIntent(id)).use { scenario ->
                        assertEquals("A bound widget must not bypass Hail's enabled biometric gate",
                            Activity.RESULT_CANCELED, scenario.result.resultCode)
                    }
                }
            }
        }
    }

    @Test fun widgetEntryForwardsTheLauncherConfigurationResult() = withBiometric(false) {
        val modulePreferences = context.getSharedPreferences(FirewallEntry.PREF_NAME, Context.MODE_PRIVATE)
        val hadLock = modulePreferences.contains(AppLock.KEY_ENABLED)
        val enabledLock = modulePreferences.getBoolean(AppLock.KEY_ENABLED, false)
        modulePreferences.edit().putBoolean(AppLock.KEY_ENABLED, false).commit()
        try {
            withBoundWidget(FirewallWidgetProvider::class.java) { id ->
                ActivityScenario.launchActivityForResult<FirewallWidgetConfigEntryActivity>(entryIntent(id)).use { scenario ->
                    val config = awaitConfiguration()
                    instrumentation.runOnMainSync {
                        assertTrue(config.window.attributes.flags and WindowManager.LayoutParams.FLAG_SECURE != 0)
                        config.findViewById<View>(FirewallR.id.hail_fw_widgetConfigConfirm).performClick()
                    }
                    val result = scenario.result
                    assertEquals(Activity.RESULT_OK, result.resultCode)
                    assertEquals("The internal screen must return the launcher its original widget ID", id,
                        requireNotNull(result.resultData).getIntExtra(AppWidgetManager.EXTRA_APPWIDGET_ID,
                            AppWidgetManager.INVALID_APPWIDGET_ID))
                }
            }
        } finally {
            modulePreferences.edit().apply {
                if (hadLock) putBoolean(AppLock.KEY_ENABLED, enabledLock) else remove(AppLock.KEY_ENABLED)
            }.commit()
        }
    }

    @Test fun widgetToggleAcceptsOfflineStopAndRefreshesPendingState() {
        requireFixtures()
        val prefs = context.getSharedPreferences(FirewallEntry.PREF_NAME, Context.MODE_PRIVATE)
        val original = prefs.all.toMap()
        val target = "com.aistra.hail.testfixture.network"
        assertFalse("This test must not replace an existing daemon", PersistentDaemonManager(context).isDaemonRunning())
        assertFalse("The fixture must not replace active manual protection", ManualFirewallState.intent(prefs))
        assertTrue("The fixture must not replace automatic protection", FreezeFirewall.tracked(context).isEmpty())
        assertFalse("The fixture must not replace existing ownership", runBlocking { PerUidFirewall.hasRecoveryState(context) })
        awaitCondition("Previous control work has completed") { !FirewallOperations.state.value.busy && !FirewallReconciler.isRunning }
        try {
            runBlocking {
                FirewallUtils.stateLock.withLock {
                    prefs.edit().clear().putString(FirewallEntry.KEY_WORKING_MODE, WorkingMode.LADB.name)
                        .putString(FirewallEntry.KEY_FIREWALL_MODE, FirewallMode.ADAPTIVE.name)
                        .putBoolean(FirewallEntry.KEY_FIREWALL_ENABLED, false)
                        .putStringSet(FirewallEntry.KEY_SELECTED_APPS, setOf(target)).commit()
                    ManualFirewallState.initialize(context, prefs)
                    // An interrupted activation leaves intent ON while the old enable flag is OFF.
                    ManualFirewallState.recordRequest(prefs, setOf(target), emptySet(), intent = true, replace = true)
                }
            }
            assertFalse("The real selected backend is unavailable", FirewallUtils.checkBackendReady(context, showToast = false))
            withBoundWidgetHost(FirewallWidgetProvider::class.java) { id, host ->
                lateinit var view: AppWidgetHostView
                instrumentation.runOnMainSync {
                    host.startListening()
                    view = host.createView(context, id, manager.getAppWidgetInfo(id))
                    FirewallWidgetProvider.updateAppWidget(context, manager, id)
                }
                fun description(): String {
                    var value = ""
                    instrumentation.runOnMainSync {
                        value = view.findViewById<View>(FirewallR.id.hail_fw_widget_layout)?.contentDescription?.toString().orEmpty()
                    }
                    return value
                }
                try {
                    awaitCondition("The widget renders pending ON intent despite the stale OFF flag") {
                        description().startsWith(context.getString(FirewallR.string.hail_fw_control_failed))
                    }
                    // Execute the PendingIntent installed by the real RemoteViews, not the dispatcher directly.
                    instrumentation.runOnMainSync {
                        assertTrue(view.findViewById<View>(FirewallR.id.hail_fw_widget_layout).performClick())
                    }
                    awaitCondition("The real widget receiver completes the accepted OFF request") {
                        val trace = FirewallControlTrace.snapshot(prefs)
                        (0 until trace.length()).any { index -> trace.getJSONObject(index).let {
                            it.getString("source") == "WIDGET" && it.getString("phase") == "COMPLETED" &&
                                !it.getBoolean("manualIntent")
                        } } && !FirewallOperations.state.value.busy
                    }
                    assertFalse("Unavailable cleanup cannot discard the user's OFF request", ManualFirewallState.intent(prefs))
                    assertTrue(ManualFirewallState.requestedKeys(prefs).isEmpty())
                    assertTrue(ManualFirewallState.pendingBlocks(prefs).isEmpty())
                    assertEquals(setOf(target), ManualFirewallState.pendingAllows(prefs))
                    assertEquals("DISABLE", ManualFirewallState.pendingChain(prefs))
                    assertEquals(setOf(target), prefs.getStringSet(FirewallEntry.KEY_SELECTED_APPS, emptySet()))
                    awaitCondition("Completion refreshes the actual widget to cleanup pending, not a speculative success") {
                        description().startsWith(context.getString(FirewallR.string.hail_fw_control_cleanup_pending))
                    }
                } finally {
                    instrumentation.runOnMainSync { host.stopListening() }
                }
            }
        } finally {
            // Keep the backend unavailable until accepted work and its bounded recovery have drained.
            awaitCondition("The widget operation finishes before fixture cleanup") { !FirewallOperations.state.value.busy }
            runBlocking {
                FirewallUtils.stateLock.withLock {
                    prefs.edit().clear().putString(FirewallEntry.KEY_WORKING_MODE, WorkingMode.LADB.name)
                        .putBoolean(ManualFirewallState.KEY_INTENT, false).commit()
                }
            }
            awaitCondition("No queued recovery may follow the restored backend") { !FirewallReconciler.isRunning }
            runBlocking { FirewallUtils.stateLock.withLock { restore(prefs, original) } }
        }
    }

    private fun requireFixtures() {
        assumeTrue("Widget entry fixtures require a disposable CI emulator",
            InstrumentationRegistry.getArguments().getString("hailCiFixtures") == "true")
    }

    private fun withBiometric(enabled: Boolean, action: () -> Unit) {
        requireFixtures()
        val present = preferences.contains(HailData.BIOMETRIC_LOGIN)
        val original = preferences.getBoolean(HailData.BIOMETRIC_LOGIN, false)
        preferences.edit().putBoolean(HailData.BIOMETRIC_LOGIN, enabled).commit()
        try {
            action()
        } finally {
            preferences.edit().apply {
                if (present) putBoolean(HailData.BIOMETRIC_LOGIN, original) else remove(HailData.BIOMETRIC_LOGIN)
            }.commit()
            device.pressHome()
        }
    }

    private fun entryIntent(id: Int) = Intent(context, FirewallWidgetConfigEntryActivity::class.java)
        .setAction(AppWidgetManager.ACTION_APPWIDGET_CONFIGURE)
        .putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, id)

    private fun assertNoInternalScreen(action: () -> Unit) {
        val monitors = internalScreens.map { instrumentation.addMonitor(it.name, null, false) }
        try {
            action()
            instrumentation.waitForIdleSync()
            monitors.forEach {
                assertEquals("Protected widget screens must not be started before host unlock", 0, it.hits)
                assertNull("Protected widget screens must not be created before host unlock", it.lastActivity)
            }
        } finally {
            monitors.forEach(instrumentation::removeMonitor)
        }
    }

    private fun withBoundWidget(provider: Class<out AppWidgetProvider>, action: (Int) -> Unit) =
        withBoundWidgetHost(provider) { id, _ -> action(id) }

    private fun withBoundWidgetHost(provider: Class<out AppWidgetProvider>, action: (Int, AppWidgetHost) -> Unit) {
        val host = AppWidgetHost(context, 0x484657)
        val id = host.allocateAppWidgetId()
        try {
            val component = ComponentName(context, provider)
            instrumentation.uiAutomation.adoptShellPermissionIdentity(Manifest.permission.BIND_APPWIDGET)
            val bound = try { manager.bindAppWidgetIdIfAllowed(id, component) }
                finally { instrumentation.uiAutomation.dropShellPermissionIdentity() }
            assertTrue("The fixture needs a real Android-bound widget", bound)
            assertEquals(component, manager.getAppWidgetInfo(id)?.provider)
            action(id, host)
        } finally {
            host.deleteAppWidgetId(id)
            WidgetTheme.clear(context, intArrayOf(id))
        }
    }

    private fun awaitCondition(message: String, predicate: () -> Boolean) {
        val deadline = SystemClock.elapsedRealtime() + 12_000
        while (SystemClock.elapsedRealtime() < deadline) {
            if (predicate()) return
            SystemClock.sleep(50)
        }
        assertTrue(message, predicate())
    }

    private fun restore(prefs: SharedPreferences, values: Map<String, *>) {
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

    private fun awaitConfiguration(): FirewallWidgetConfigActivity {
        var result: FirewallWidgetConfigActivity? = null
        val deadline = SystemClock.elapsedRealtime() + 10_000
        while (result == null && SystemClock.elapsedRealtime() < deadline) {
            instrumentation.runOnMainSync {
                result = ActivityLifecycleMonitorRegistry.getInstance().getActivitiesInStage(Stage.RESUMED)
                    .filterIsInstance<FirewallWidgetConfigActivity>().firstOrNull()
            }
            if (result == null) SystemClock.sleep(50)
        }
        return requireNotNull(result) { "The authenticated entry did not open the internal configuration" }
    }
}
