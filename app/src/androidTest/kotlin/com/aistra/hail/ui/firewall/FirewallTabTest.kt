package com.aistra.hail.ui.firewall

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Rect
import android.os.Build
import android.os.SystemClock
import android.view.View
import android.view.WindowManager
import android.widget.RadioButton
import android.widget.TextView
import androidx.navigation.fragment.NavHostFragment
import androidx.appcompat.app.AppCompatDelegate
import androidx.preference.PreferenceManager
import androidx.recyclerview.widget.RecyclerView
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry
import androidx.test.runner.lifecycle.Stage
import androidx.test.uiautomator.By
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.Until
import com.aistra.hail.R
import com.aistra.hail.app.HailData
import com.aistra.hail.ui.main.MainActivity
import com.aistra.hail.firewall.FirewallMode
import com.aistra.hail.firewall.WorkingMode
import com.aistra.hail.firewall.adapters.AppListAdapter
import com.aistra.hail.firewall.firewall.FirewallTargets
import com.aistra.hail.firewall.model.AppInfo
import com.google.android.material.button.MaterialButton
import com.aistra.hail.firewall.security.AppLock
import com.aistra.hail.firewall.ui.BackendSettingsActivity
import com.aistra.hail.firewall.ui.AppearanceSettingsActivity
import com.aistra.hail.firewall.ui.FirewallTheme
import com.aistra.hail.firewall.ui.FirewallFragment
import com.aistra.hail.firewall.ui.FirewallSettingsActivity
import com.aistra.hail.firewall.ui.SettingsActivity
import com.aistra.hail.firewall.R as FirewallR
import com.aistra.hail.firewall.ui.MainActivity as FirewallEntry
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/** These tests use disposable CI settings; none enable a backend or apply a network rule. */
@RunWith(AndroidJUnit4::class)
class FirewallTabTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val device = UiDevice.getInstance(instrumentation)
    private val preferences = context.getSharedPreferences(FirewallEntry.PREF_NAME, Context.MODE_PRIVATE)
    private val uiPreferences = context.getSharedPreferences("hail_firewall_ui", Context.MODE_PRIVATE)
    private val hailPreferences = PreferenceManager.getDefaultSharedPreferences(context)

    @Test fun firewallTabShowsInstalledAppsInsideHailAndSurvivesRecreation() = withSettings {
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            openTab()
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) {
                assertTrue(device.wait(Until.hasObject(By.text(context.getString(R.string.firewall_android_requirement))), 10_000))
                scenario.onActivity { activity ->
                    assertEquals(R.id.nav_firewall, controller(activity).currentDestination?.id)
                    assertNull(activity.findViewById<View>(FirewallR.id.hail_fw_recyclerView))
                }
                capture(scenario, "unsupported")
                return@use
            }

            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) {
                assertTrue(device.wait(Until.hasObject(By.text(context.getString(FirewallR.string.hail_fw_android11_unsupported_message))), 10_000))
                assertFalse("Compatibility advice must not block the tab with a dialog",
                    device.hasObject(By.res("android", "button1")))
            }
            awaitAppRows(scenario)
            var firstPackage = ""
            scenario.onActivity { activity ->
                assertEquals(MainActivity::class.java, activity.javaClass)
                assertEquals(R.id.nav_firewall, controller(activity).currentDestination?.id)
                val nav = activity.supportFragmentManager.findFragmentById(R.id.nav_host_fragment) as NavHostFragment
                val tab = nav.childFragmentManager.primaryNavigationFragment as FirewallTabFragment
                assertTrue(tab.childFragmentManager.findFragmentById(R.id.firewall_fragment_container) is FirewallFragment)
                val list = activity.findViewById<RecyclerView>(FirewallR.id.hail_fw_recyclerView)
                val rows = (list.adapter as AppListAdapter).currentList
                assertTrue("The tab must contain installed apps, not a launch button or placeholder", rows.isNotEmpty())
                firstPackage = rows.first().packageName
                assertNotNull(context.packageManager.getApplicationInfo(firstPackage, 0))
                assertFalse(activity.findViewById<TextView>(FirewallR.id.hail_fw_appName).text.isNullOrBlank())
                assertTrue(activity.window.attributes.flags and WindowManager.LayoutParams.FLAG_SECURE != 0)
            }
            capture(scenario, "installed-apps", firstPackage)

            repeat(3) {
                awaitHostResource(R.id.nav_apps).click()
                openTab()
                awaitAppRows(scenario)
            }
            scenario.recreate()
            awaitAppRows(scenario)
            scenario.onActivity { assertEquals(R.id.nav_firewall, controller(it).currentDestination?.id) }
            device.pressBack()
            waitFor("Back returns to Hail Home") {
                var home = false
                scenario.onActivity { home = controller(it).currentDestination?.id == R.id.nav_home }
                home
            }
            openTab()
            awaitAppRows(scenario)
            capture(scenario, "after-recreation")
        }
    }

    @Test fun foregroundOptionAndAdvancedSettingsAreReachableWithoutLeavingHail() = withSettings {
        assumeTrue(Build.VERSION.SDK_INT >= Build.VERSION_CODES.R)
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            openTab()
            awaitAppRows(scenario)
            awaitFirewallResource(FirewallR.id.hail_fw_foregroundAccessButton).click()
            val settings = awaitActivity(FirewallSettingsActivity::class.java)
            instrumentation.runOnMainSync {
                val option = settings.findViewById<RadioButton>(FirewallR.id.hail_fw_radioModeSmartForeground)
                assertNotNull("Foreground access must be a real selectable mode", option)
                assertTrue(option.isEnabled)
                option.performClick()
                assertTrue(settings.window.attributes.flags and WindowManager.LayoutParams.FLAG_SECURE != 0)
            }
            waitFor("Foreground option is saved") {
                preferences.getString(FirewallEntry.KEY_FIREWALL_MODE, null) == FirewallMode.SMART_FOREGROUND.name
            }
            assertFalse("Selecting a mode must not silently enable networking controls",
                preferences.getBoolean(FirewallEntry.KEY_FIREWALL_ENABLED, false))
            device.pressBack()
            awaitActivity(MainActivity::class.java)
            awaitAppRows(scenario)
            awaitFirewallResource(FirewallR.id.hail_fw_settingsButton).click()
            awaitActivity(SettingsActivity::class.java)
            assertEquals(context.packageName, device.currentPackageName)
            device.pressBack()
            awaitActivity(MainActivity::class.java)
            awaitAppRows(scenario)
            capture(scenario, "foreground-selected")
        }
    }

    @Test fun hybridRowsExposeThreeAccessibleRulesAndPersistSelection() = withSettings {
        assumeTrue(Build.VERSION.SDK_INT >= Build.VERSION_CODES.R)
        preferences.edit().putString(FirewallEntry.KEY_FIREWALL_MODE, FirewallMode.HYBRID.name).commit()
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            openTab()
            awaitAppRows(scenario)

            val ruleIds = listOf(
                FirewallR.id.hail_fw_modeScreenOff to FirewallTargets.APP_MODE_SCREEN_LOCK,
                FirewallR.id.hail_fw_modeForegroundOnly to FirewallTargets.APP_MODE_SMART_FOREGROUND,
                FirewallR.id.hail_fw_modeAlways to FirewallTargets.APP_MODE_INHERIT
            )
            var target: AppInfo? = null
            scenario.onActivity { activity ->
                val list = activity.findViewById<RecyclerView>(FirewallR.id.hail_fw_recyclerView)
                val liveAdapter = list.adapter as AppListAdapter
                val app = liveAdapter.currentList.first { it.isSelectable }
                target = app

                // Rebind the same recycled holder to check that all three choices reset correctly.
                val clicks = mutableListOf<AppInfo>()
                val adapter = AppListAdapter(onAppClick = { clicks.add(it) }, onAppLongClick = {})
                adapter.setMode(FirewallMode.HYBRID)
                val holder = adapter.onCreateViewHolder(list, 0)
                fun buttons() = ruleIds.map { (id, _) ->
                    holder.itemView.findViewById<MaterialButton>(id)
                }
                holder.bind(app.copy(isSelected = false))
                assertEquals(View.VISIBLE, holder.itemView.findViewById<View>(FirewallR.id.hail_fw_appModeControls).visibility)
                assertTrue(buttons().all { it.isEnabled && !it.isSelected && !it.contentDescription.isNullOrBlank() })
                for ((index, rule) in ruleIds.withIndex()) {
                    assertTrue(buttons()[index].performClick())
                    assertEquals(rule.second, clicks.last().appFirewallMode)
                    assertTrue(clicks.last().isSelected)
                    holder.bind(clicks.last())
                    assertEquals(1, buttons().count { it.isSelected })
                    assertTrue(buttons()[index].isSelected)
                }
                adapter.setSelectionEnabled(false)
                holder.bind(clicks.last())
                assertTrue(buttons().none { it.isEnabled })
                adapter.setSelectionEnabled(true)
                holder.bind(app.copy(hasInternet = false, isSelected = false))
                assertTrue(buttons().none { it.isEnabled || it.isSelected })
                adapter.setMode(FirewallMode.DEFAULT)
                holder.bind(app)
                assertEquals(View.GONE, holder.itemView.findViewById<View>(FirewallR.id.hail_fw_appModeControls).visibility)
            }

            val app = requireNotNull(target)
            for ((id, mode) in ruleIds) {
                scenario.onActivity { activity ->
                    val list = activity.findViewById<RecyclerView>(FirewallR.id.hail_fw_recyclerView)
                    val adapter = list.adapter as AppListAdapter
                    list.scrollToPosition(adapter.currentList.indexOfFirst { it.key == app.key }.also { assertTrue(it >= 0) })
                }
                waitFor("The selected app rule is visible and tappable") {
                    var clicked = false
                    scenario.onActivity { activity ->
                        val list = activity.findViewById<RecyclerView>(FirewallR.id.hail_fw_recyclerView)
                        val adapter = list.adapter as AppListAdapter
                        val position = adapter.currentList.indexOfFirst { it.key == app.key }
                        if (position >= 0) {
                            val button = list.findViewHolderForAdapterPosition(position)
                                ?.itemView?.findViewById<MaterialButton>(id)
                            if (button?.isEnabled == true && button.isShown) clicked = button.performClick()
                        }
                    }
                    clicked
                }
                waitFor("Rule ${mode} is saved for the app") {
                    val selected = preferences.getStringSet(FirewallEntry.KEY_SELECTED_APPS, emptySet()).orEmpty()
                    val modes = JSONObject(preferences.getString(FirewallEntry.KEY_APP_MODES, "{}") ?: "{}")
                    app.key in selected && modes.optInt(app.key, FirewallTargets.APP_MODE_INHERIT) == mode
                }
            }
            assertFalse("Configuring an app must not enable the firewall",
                preferences.getBoolean(FirewallEntry.KEY_FIREWALL_ENABLED, false))
            capture(scenario, "hybrid-per-app-rules")
        }
    }

    @Test fun vpnModeExplainsWhyForegroundTrackingNeedsAnotherBackend() = withSettings(WorkingMode.VPN) {
        assumeTrue(Build.VERSION.SDK_INT >= Build.VERSION_CODES.R)
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            openTab()
            awaitAppRows(scenario)
            val shortcut = awaitFirewallResource(FirewallR.id.hail_fw_foregroundAccessButton)
            assertEquals(context.getString(FirewallR.string.hail_fw_foreground_access_requires_backend), shortcut.text)
            shortcut.click()
            awaitActivity(BackendSettingsActivity::class.java)
            device.pressBack()
            awaitActivity(MainActivity::class.java)
            scenario.onActivity { it.startActivity(Intent(it, FirewallSettingsActivity::class.java)) }
            val settings = awaitActivity(FirewallSettingsActivity::class.java)
            instrumentation.runOnMainSync {
                assertFalse("VPN must not offer an unsupported foreground exception",
                    settings.findViewById<RadioButton>(FirewallR.id.hail_fw_radioModeSmartForeground).isEnabled)
                assertEquals(View.VISIBLE, settings.findViewById<View>(FirewallR.id.hail_fw_vpnModeNotice).visibility)
            }
            device.pressBack()
            awaitActivity(MainActivity::class.java)
            awaitAppRows(scenario)
            capture(scenario, "vpn-capability")
        }
    }

    @Test fun notificationEntryOpensTheFirewallTabAndAddsNoSecondLauncher() = withSettings {
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            var originalHost: MainActivity? = null
            scenario.onActivity {
                originalHost = it
                it.startActivity(Intent(it, FirewallEntry::class.java))
            }
            waitFor("Firewall entry returns to the resumed Hail host on the Firewall tab") {
                var returned = false
                instrumentation.runOnMainSync {
                    val resumedHost = ActivityLifecycleMonitorRegistry.getInstance().getActivitiesInStage(Stage.RESUMED)
                        .filterIsInstance<MainActivity>().firstOrNull()
                    returned = resumedHost != null && resumedHost === originalHost &&
                        controller(resumedHost).currentDestination?.id == R.id.nav_firewall
                }
                returned
            }
            val launchers = context.packageManager.queryIntentActivities(
                Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER).setPackage(context.packageName), 0)
            assertEquals("Hail must expose a single launcher entry", listOf(MainActivity::class.java.name),
                launchers.map { it.activityInfo.name })
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) awaitAppRows(scenario)
        }
    }

    @Test fun appearanceOverridesOnlyRebuildTheFirewallView() = withSettings {
        assumeTrue(Build.VERSION.SDK_INT >= Build.VERSION_CODES.R)
        val originalGlobalNight = AppCompatDelegate.getDefaultNightMode()
        val originalGlobalLocales = AppCompatDelegate.getApplicationLocales().toLanguageTags()
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            openTab()
            awaitAppRows(scenario)
            var host: MainActivity? = null
            scenario.onActivity {
                host = it
                it.startActivity(Intent(it, AppearanceSettingsActivity::class.java))
            }
            awaitActivity(AppearanceSettingsActivity::class.java)
            preferences.edit()
                .putInt(FirewallEntry.KEY_NIGHT_MODE, AppCompatDelegate.MODE_NIGHT_NO)
                .putBoolean(FirewallEntry.KEY_USE_MONOCHROME, true)
                .putString(FirewallTheme.KEY_LOCALE, "pt")
                .commit()
            device.pressBack()
            awaitActivity(MainActivity::class.java)
            waitFor("The Firewall view alone adopts its local appearance") {
                var themed = false
                scenario.onActivity { activity ->
                    assertSame("Hail activity must not be recreated by Firewall appearance", host, activity)
                    val list = activity.findViewById<RecyclerView>(FirewallR.id.hail_fw_recyclerView)
                    val config = list?.context?.resources?.configuration
                    themed = config != null &&
                        (config.uiMode and Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_NO &&
                        config.locales.get(0)?.language == "pt"
                }
                themed
            }
            awaitAppRows(scenario)
            assertEquals(originalGlobalNight, AppCompatDelegate.getDefaultNightMode())
            assertEquals(originalGlobalLocales, AppCompatDelegate.getApplicationLocales().toLanguageTags())
            // Context wrapping must still let the real profiles sheet attach to the Hail activity.
            awaitFirewallResource(FirewallR.id.hail_fw_profileButton).click()
            waitFor("Profiles sheet attaches under a locally themed context") {
                var shown = false
                scenario.onActivity { shown = it.findViewById<View>(FirewallR.id.hail_fw_profilesEmptyState)?.isShown == true }
                shown
            }
            device.pressBack()
            awaitAppRows(scenario)
            capture(scenario, "local-appearance")
        }
    }

    @Test fun sharedShizukuConnectionIsVisibleWhenBackendIsLocked() = withSettings(WorkingMode.SHIZUKU) {
        assumeTrue(Build.VERSION.SDK_INT >= Build.VERSION_CODES.R)
        // A persisted manual enable intent alone must prevent changing backend,
        // even when runtime activation or the saved elapsed timestamp is absent.
        preferences.edit().putBoolean(FirewallEntry.KEY_FIREWALL_ENABLED, true)
            .remove(FirewallEntry.KEY_FIREWALL_SAVED_ELAPSED).commit()
        ActivityScenario.launch(BackendSettingsActivity::class.java).use { scenario ->
            scenario.onActivity { activity ->
                assertTrue(activity.findViewById<View>(FirewallR.id.hail_fw_tvWorkingModeLocked).visibility == View.VISIBLE)
                assertTrue(activity.findViewById<TextView>(FirewallR.id.hail_fw_sharedShizukuStatus).visibility == View.VISIBLE)
                val reconnect = activity.findViewById<MaterialButton>(FirewallR.id.hail_fw_sharedShizukuConnect)
                assertTrue("Protection lock must not disable reconnect", reconnect.isEnabled)
                assertEquals(WorkingMode.SHIZUKU, WorkingMode.of(activity))
                assertTrue(com.aistra.hail.firewall.utils.FirewallUtils.backendChangeLocked(activity, preferences))
            }
        }
    }

    private fun withSettings(mode: WorkingMode = WorkingMode.LADB, action: () -> Unit) {
        assumeTrue("Firewall UI tests only change disposable CI settings",
            InstrumentationRegistry.getArguments().getString("hailCiFixtures") == "true")
        val savedFirewall = preferences.all
        val savedUi = uiPreferences.all
        val hadBiometric = hailPreferences.contains(HailData.BIOMETRIC_LOGIN)
        val biometric = hailPreferences.getBoolean(HailData.BIOMETRIC_LOGIN, false)
        preferences.edit().clear()
            .putString(FirewallEntry.KEY_WORKING_MODE, mode.name)
            .putString(FirewallEntry.KEY_FIREWALL_MODE, FirewallMode.ADAPTIVE.name)
            .putString(FirewallEntry.KEY_LAST_SEEN_CHANGELOG, FirewallEntry.changelogId(context))
            .putBoolean(FirewallEntry.KEY_FIREWALL_ENABLED, false)
            .putBoolean(FirewallEntry.KEY_SHOW_SYSTEM_APPS, true)
            .putBoolean(FirewallEntry.KEY_HIDE_NO_INTERNET_APPS, false)
            .putBoolean(FirewallEntry.KEY_AUTO_CHECK_UPDATES, false)
            .putBoolean(AppLock.KEY_ENABLED, false)
            .commit()
        uiPreferences.edit().putBoolean("onboarding_complete", true).putBoolean("tour_shown", true).commit()
        hailPreferences.edit().putBoolean(HailData.BIOMETRIC_LOGIN, false).commit()
        try {
            action()
        } finally {
            restore(preferences, savedFirewall)
            restore(uiPreferences, savedUi)
            hailPreferences.edit().apply {
                if (hadBiometric) putBoolean(HailData.BIOMETRIC_LOGIN, biometric) else remove(HailData.BIOMETRIC_LOGIN)
            }.commit()
            device.pressHome()
        }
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

    private fun controller(activity: MainActivity) =
        (activity.supportFragmentManager.findFragmentById(R.id.nav_host_fragment) as NavHostFragment).navController

    private fun openTab() { awaitHostResource(R.id.nav_firewall).click() }

    private fun awaitHostResource(id: Int) = requireNotNull(device.wait(Until.findObject(
        By.res(context.packageName, context.resources.getResourceEntryName(id))), 12_000))

    private fun awaitFirewallResource(id: Int): androidx.test.uiautomator.UiObject2 {
        val selector = By.res(context.packageName, context.resources.getResourceEntryName(id))
        if (!device.hasObject(selector)) swipeFirewallHeader(up = false)
        return awaitHostResource(id)
    }

    private fun awaitAppRows(scenario: ActivityScenario<MainActivity>) {
        try {
            waitFor("Installed apps are loaded") {
                var populated = false
                scenario.onActivity {
                    populated = (it.findViewById<RecyclerView>(FirewallR.id.hail_fw_recyclerView)?.adapter?.itemCount ?: 0) > 0
                }
                populated
            }
            var visible = false
            scenario.onActivity { visible = visibleAppRows(it.findViewById(FirewallR.id.hail_fw_recyclerView)) > 0 }
            // Long translated setup text must scroll away on a small phone without
            // turning the RecyclerView into an unbounded, non-virtualized list.
            if (!visible) swipeFirewallHeader(up = true)
            waitFor("At least one app card and its label are actually visible on screen") {
                scenario.onActivity { visible = visibleAppRows(it.findViewById(FirewallR.id.hail_fw_recyclerView)) > 0 }
                visible
            }
        } catch (failure: AssertionError) {
            runCatching { capture(scenario, "app-rows-failure") }
            throw failure
        }
    }

    private fun visibleAppRows(list: RecyclerView?): Int {
        if (list?.isShown != true) return 0
        return (0 until list.childCount).count { index ->
            val row = list.getChildAt(index)
            val label = row.findViewById<TextView>(FirewallR.id.hail_fw_appName)
            val rowBounds = Rect()
            val labelBounds = Rect()
            label != null && !label.text.isNullOrBlank() && row.alpha > 0f &&
                row.getGlobalVisibleRect(rowBounds) && label.getGlobalVisibleRect(labelBounds) &&
                rowBounds.height() >= minOf(row.height, (48 * list.resources.displayMetrics.density).toInt()) &&
                labelBounds.height() >= label.height && labelBounds.width() > 0
        }
    }

    private fun swipeFirewallHeader(up: Boolean) {
        val bounds = awaitHostResource(FirewallR.id.hail_fw_main).visibleBounds
        val inset = (bounds.height() / 10).coerceAtLeast(1)
        val top = bounds.top + inset
        val bottom = bounds.bottom - inset
        device.swipe(bounds.centerX(), if (up) bottom else top,
            bounds.centerX(), if (up) top else bottom, 30)
    }

    private fun <T : Activity> awaitActivity(type: Class<T>): T {
        var result: T? = null
        waitFor("${type.simpleName} is resumed") {
            instrumentation.runOnMainSync {
                result = ActivityLifecycleMonitorRegistry.getInstance().getActivitiesInStage(Stage.RESUMED)
                    .firstOrNull { type.isInstance(it) }?.let(type::cast)
            }
            result != null
        }
        return requireNotNull(result)
    }

    private fun waitFor(message: String, predicate: () -> Boolean) {
        val deadline = SystemClock.elapsedRealtime() + 15_000
        do {
            if (predicate()) return
            SystemClock.sleep(75)
        } while (SystemClock.elapsedRealtime() < deadline)
        fail(message)
    }

    private fun capture(scenario: ActivityScenario<MainActivity>, name: String, samplePackage: String = "") {
        val directory = requireNotNull(context.getExternalFilesDir("verification")).resolve("firewall-ui").apply { mkdirs() }
        val stem = "api-${Build.VERSION.SDK_INT}-$name"
        var rows = 0
        val layout = JSONObject()
        scenario.onActivity { activity ->
            val root = activity.window.decorView
            assertTrue(root.width > 0 && root.height > 0)
            // Render only the disposable test view. Production FLAG_SECURE remains enabled.
            val image = Bitmap.createBitmap(root.width, root.height, Bitmap.Config.ARGB_8888)
            root.draw(Canvas(image))
            File(directory, "$stem.png").outputStream().use { image.compress(Bitmap.CompressFormat.PNG, 100, it) }
            image.recycle()
            val list = activity.findViewById<RecyclerView>(FirewallR.id.hail_fw_recyclerView)
            rows = list?.adapter?.itemCount ?: 0
            layout.put("visibleAppRows", visibleAppRows(list))
                .put("recyclerHeight", list?.height ?: 0)
                .put("attachedChildren", list?.childCount ?: 0)
                .put("viewportHeight", activity.findViewById<View>(FirewallR.id.hail_fw_main)?.height ?: 0)
                .put("headerHeight", activity.findViewById<View>(FirewallR.id.hail_fw_firewallHeader)?.height ?: 0)
        }
        File(directory, "$stem.json").writeText(JSONObject().apply {
            put("api", Build.VERSION.SDK_INT)
            put("destination", "Hail Firewall tab")
            put("installedAppRows", rows)
            put("layout", layout)
            put("sampleInstalledPackage", samplePackage)
            put("workingMode", preferences.getString(FirewallEntry.KEY_WORKING_MODE, ""))
            put("firewallMode", preferences.getString(FirewallEntry.KEY_FIREWALL_MODE, ""))
            put("firewallEnabled", preferences.getBoolean(FirewallEntry.KEY_FIREWALL_ENABLED, false))
        }.toString(2))
    }
}
