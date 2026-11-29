package com.aistra.hail.ui.firewall

import android.Manifest
import android.app.Activity
import android.appwidget.AppWidgetHost
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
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
import com.aistra.hail.firewall.ui.FirewallWidgetConfigActivity
import com.aistra.hail.firewall.ui.MainActivity as FirewallEntry
import com.aistra.hail.firewall.ui.ProfileWidgetConfigActivity
import com.aistra.hail.firewall.widgets.FirewallWidgetProvider
import com.aistra.hail.firewall.widgets.ProfileWidgetProvider
import com.aistra.hail.firewall.widgets.WidgetTheme
import com.aistra.hail.firewall.R as FirewallR
import com.aistra.hail.ui.DeviceUnlock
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

    private fun withBoundWidget(provider: Class<out AppWidgetProvider>, action: (Int) -> Unit) {
        val host = AppWidgetHost(context, 0x484657)
        val id = host.allocateAppWidgetId()
        try {
            val component = ComponentName(context, provider)
            instrumentation.uiAutomation.adoptShellPermissionIdentity(Manifest.permission.BIND_APPWIDGET)
            val bound = try { manager.bindAppWidgetIdIfAllowed(id, component) }
                finally { instrumentation.uiAutomation.dropShellPermissionIdentity() }
            assertTrue("The fixture needs a real Android-bound widget", bound)
            assertEquals(component, manager.getAppWidgetInfo(id)?.provider)
            action(id)
        } finally {
            host.deleteAppWidgetId(id)
            WidgetTheme.clear(context, intArrayOf(id))
        }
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
