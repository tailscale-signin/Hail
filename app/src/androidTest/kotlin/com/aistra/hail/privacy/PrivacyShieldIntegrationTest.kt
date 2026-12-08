package com.aistra.hail.privacy

import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Rect
import android.net.Uri
import android.os.Build
import android.os.SystemClock
import android.provider.Settings
import android.view.WindowManager
import android.view.accessibility.AccessibilityNodeInfo
import androidx.navigation.fragment.NavHostFragment
import androidx.core.graphics.ColorUtils
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.preference.PreferenceManager
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.BySelector
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.UiObject2
import androidx.test.uiautomator.Until
import com.aistra.hail.R
import com.aistra.hail.app.AppInfo
import com.aistra.hail.app.HailData
import com.aistra.hail.firewall.privacy.PrivacyEnforcementCoordinator
import com.aistra.hail.firewall.utils.FirewallUtils
import com.aistra.hail.firewall.utils.FreezeFirewall
import com.aistra.hail.ui.captureResultToastTextElements
import com.aistra.hail.ui.main.MainActivity
import com.aistra.hail.ui.privacy.PrivacyShieldFragment
import com.google.android.material.navigation.NavigationBarView
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/** Exercises saved privacy preferences and navigation without applying freeze or firewall policies. */
@RunWith(AndroidJUnit4::class)
class PrivacyShieldIntegrationTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val device = UiDevice.getInstance(instrumentation)

    @Test fun privacyTabShowsProtectionControlsWithoutAnAuditor() = withUnlockedHail {
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            hostItem(R.id.nav_privacy).click()
            awaitText(R.string.privacy_access_title)
            scenario.onActivity { activity ->
                val host = activity.supportFragmentManager.findFragmentById(R.id.nav_host_fragment) as NavHostFragment
                assertEquals(R.id.nav_privacy, host.navController.currentDestination?.id)
                assertTrue(host.childFragmentManager.primaryNavigationFragment is PrivacyShieldFragment)
                val navigation = requireNotNull(activity.findViewById<NavigationBarView>(R.id.bottom_nav)
                    ?: activity.findViewById<NavigationBarView>(R.id.nav_rail))
                assertEquals("The navigation menu must fit the five-item bottom bar", 5, navigation.menu.size())
                assertNotNull(navigation.menu.findItem(R.id.nav_privacy))
                assertNull("About belongs under Settings", navigation.menu.findItem(R.id.nav_about))
                assertTrue(activity.window.attributes.flags and WindowManager.LayoutParams.FLAG_SECURE != 0)
            }
            capture(scenario, "settings-access", listOf(R.string.privacy_access_title, R.string.privacy_lock_hail))
            awaitText(R.string.privacy_lock_hail_summary)
            assertFalse("Reading descriptions must not enable authentication", HailData.biometricLogin)
            val controls = listOf(
                R.string.privacy_lock_hail to R.string.privacy_lock_hail_summary,
                R.string.privacy_require_device_unlock to R.string.privacy_require_device_unlock_summary,
                R.string.privacy_hide_recents to R.string.privacy_hide_recents_summary,
                R.string.privacy_recent_shortcuts to R.string.privacy_recent_shortcuts_summary,
                R.string.privacy_guard_enabled to R.string.privacy_guard_summary,
                R.string.privacy_guard_strict to R.string.privacy_guard_strict_summary,
                R.string.privacy_firewall_frozen_apps to R.string.privacy_firewall_frozen_apps_help,
                R.string.privacy_refreeze_enabled to R.string.privacy_refreeze_summary,
                R.string.privacy_lockdown_enabled to R.string.privacy_lockdown_summary,
                R.string.privacy_lockdown_screen_off to R.string.privacy_lockdown_screen_off_summary,
                R.string.privacy_restore_enabled to R.string.privacy_restore_summary,
                R.string.privacy_firewall_launch_toast to R.string.privacy_firewall_launch_toast_summary,
                R.string.privacy_hide_notification_details to R.string.privacy_hide_notification_details_summary,
                R.string.privacy_record_diagnostics to R.string.privacy_record_diagnostics_summary,
                R.string.privacy_diagnostics_enabled to R.string.privacy_diagnostics_summary
            )
            for ((control, summary) in controls) {
                // Locate the complete rendered row in one settled viewport. A title-only
                // UiAutomator hit at the edge can leave its description above the next
                // forward swipe; merged Compose text can also contain line separators.
                val labels = listOf(control, summary)
                val forward = settledReadableBounds(scenario, labels, requireVisible = true)
                val visible = if (forward.settled) forward else
                    settledReadableBounds(scenario, labels, requireVisible = true, initiallyUpwards = true)
                assertTrue("Each privacy toggle must have an always-visible description: " +
                    "${context.getString(control)} / ${context.getString(summary)}; " +
                    "bounds=${visible.bounds}, viewport=${visible.viewport}", visible.settled)
                assertNoDashboardActions()
                if (control == R.string.privacy_refreeze_enabled) capture(scenario, "settings-automation")
            }
            capture(scenario, "settings-diagnostics", listOf(R.string.privacy_diagnostics_enabled))
            for (removed in listOf("PrivacyAuditRepository", "PrivacyAuditSnapshot", "PrivacySnapshotCache")) {
                try {
                    Class.forName("com.aistra.hail.privacy.$removed", false, context.classLoader)
                    fail("Removed permission inventory must not be packaged: $removed")
                } catch (_: ClassNotFoundException) {
                    // The app cannot silently retain its old capability inventory.
                }
            }
        }
    }

    @Test fun launchProtectionPreferenceSurvivesRecreation() = withUnlockedHail {
        val original = PrivacyEnforcementCoordinator.launchGuardEnabled(context)
        try {
            PrivacyEnforcementCoordinator.setLaunchGuardEnabled(context, false)
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                hostItem(R.id.nav_privacy).click()
                if (Build.VERSION.SDK_INT < 33) {
                    scrollTo(By.textContains(context.getString(R.string.privacy_guard_enabled)))
                    assertTrue(switchMatches(R.string.privacy_guard_enabled, checked = false, enabled = false))
                    awaitText(R.string.privacy_guard_summary)
                    awaitText(R.string.privacy_firewall_requirement)
                    scenario.recreate()
                    scrollTo(By.textContains(context.getString(R.string.privacy_guard_enabled)))
                    assertTrue(switchMatches(R.string.privacy_guard_enabled, checked = false, enabled = false))
                    assertFalse(PrivacyEnforcementCoordinator.launchGuardEnabled(context))
                    return@use
                }
                try {
                    scrollTo(By.textContains(context.getString(R.string.privacy_guard_strict)))
                    awaitText(R.string.privacy_guard_strict_summary)
                    awaitText(R.string.privacy_strict_requires_launch_guard)
                    assertTrue(switchMatches(R.string.privacy_guard_strict,
                        checked = PrivacyEnforcementCoordinator.strictLaunchEnabled(context), enabled = false))
                    clickSwitch(R.string.privacy_guard_enabled, checkedBeforeClick = false, upwards = true)
                    waitFor("The switch writes the real launch guard preference") {
                        PrivacyEnforcementCoordinator.launchGuardEnabled(context)
                    }
                    scenario.recreate()
                    waitFor("Privacy destination survives recreation") {
                        var restored = false
                        scenario.onActivity { restored = controller(it).currentDestination?.id == R.id.nav_privacy }
                        restored
                    }
                    assertTrue("The real preference survives activity recreation",
                        PrivacyEnforcementCoordinator.launchGuardEnabled(context))
                    clickSwitch(R.string.privacy_guard_enabled, checkedBeforeClick = true)
                    waitFor("The recreated switch controls the real preference") {
                        !PrivacyEnforcementCoordinator.launchGuardEnabled(context)
                    }
                } catch (failure: Throwable) {
                    // Preserve the actual failed state; the next test otherwise replaces this screen.
                    runCatching { capture(scenario, "launch-guard-failure") }
                    runCatching {
                        val directory = File(requireNotNull(context.getExternalFilesDir(null)), "verification-privacy")
                            .apply { mkdirs() }
                        device.dumpWindowHierarchy(File(directory, "launch-guard-failure.xml"))
                    }
                    throw failure
                }
            }
        } finally {
            PrivacyEnforcementCoordinator.setLaunchGuardEnabled(context, original)
        }
    }

    @Test fun failedLockdownRequestLeavesSwitchReadyToRetry() = withUnlockedHail {
        val original = PrivacyLockdownStore.read(context)
        assertFalse("The disposable fixture starts without requested lockdown", original.requested)
        assertTrue("The fixture has no lockdown changes to undo", original.releaseRecovery.isEmpty())
        assertTrue(PrivacyEnforcementCoordinator.trackedLockdownKeys(context).isEmpty())
        val savedSelection = mutableListOf<AppInfo>()
        instrumentation.runOnMainSync {
            savedSelection.addAll(HailData.checkedList)
            HailData.checkedList.clear()
        }
        try {
            ActivityScenario.launch(MainActivity::class.java).use {
                hostItem(R.id.nav_privacy).click()
                scrollTo(By.textContains(context.getString(R.string.privacy_lockdown_enabled)))
                if (Build.VERSION.SDK_INT < 33) {
                    assertTrue(switchMatches(R.string.privacy_lockdown_enabled, checked = false, enabled = false))
                    return@use
                }
                val feedback = captureResultToastTextElements(instrumentation, context.packageName) {
                    clickSwitch(R.string.privacy_lockdown_enabled, checkedBeforeClick = false)
                }
                assertTrue("An empty selection reports the failed user request",
                    feedback.flatten().contains(context.getString(R.string.privacy_lockdown_change_failed)))
                waitFor("A failed request leaves lockdown off and ready for another attempt") {
                    !PrivacyRuntime.state.value.lockdownRequested && !PrivacyRuntime.state.value.busy &&
                        switchMatches(R.string.privacy_lockdown_enabled, checked = false, enabled = true)
                }
                assertTrue("The failed request must not acquire network rules",
                    PrivacyEnforcementCoordinator.trackedLockdownKeys(context).isEmpty())
            }
        } finally {
            // Supersede and finish any queued request before restoring real managed apps.
            try {
                runBlocking { PrivacyRuntime.requestLockdownChange(context, false).join() }
            } finally {
                instrumentation.runOnMainSync {
                    HailData.checkedList.clear()
                    HailData.checkedList.addAll(savedSelection)
                }
            }
        }
    }

    @Test fun queuedAutomaticFirewallOffSurvivesActivityRecreation() = withUnlockedHail {
        assertTrue("The disposable fixture has no automatic rules to release", FreezeFirewall.tracked(context).isEmpty())
        val savedFirewall = context.getSharedPreferences(com.aistra.hail.firewall.ui.MainActivity.PREF_NAME,
            Context.MODE_PRIVATE)
        val present = savedFirewall.contains(FreezeFirewall.KEY_AUTOMATIC_ENABLED)
        val original = FreezeFirewall.automaticEnabled(context)
        val lockOwner = Any()
        var holdingLock = false
        try {
            runBlocking { assertTrue(FreezeFirewall.requestAutomaticEnabled(context, true).await()) }
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                hostItem(R.id.nav_privacy).click()
                scrollTo(By.textContains(context.getString(R.string.privacy_firewall_frozen_apps)))
                runBlocking { FirewallUtils.stateLock.lock(lockOwner) }
                holdingLock = true
                try {
                    clickSwitch(R.string.privacy_firewall_frozen_apps, checkedBeforeClick = true)
                    waitFor("The real setting request is waiting for the firewall lock") {
                        switchMatches(R.string.privacy_firewall_frozen_apps, checked = true, enabled = false)
                    }
                    assertTrue("The queued request has not yet changed the saved setting", FreezeFirewall.automaticEnabled(context))
                    scenario.recreate()
                    waitFor("Privacy returns while the old setting request remains queued") {
                        var privacy = false
                        scenario.onActivity { privacy = controller(it).currentDestination?.id == R.id.nav_privacy }
                        privacy
                    }
                } finally {
                    FirewallUtils.stateLock.unlock(lockOwner)
                    holdingLock = false
                }
                waitFor("The application-owned Off request survives Activity recreation") {
                    !FreezeFirewall.automaticEnabled(context)
                }
                scrollTo(By.textContains(context.getString(R.string.privacy_firewall_frozen_apps)))
                waitFor("The recreated screen observes completion without another resume") {
                    switchMatches(R.string.privacy_firewall_frozen_apps, checked = false,
                        enabled = Build.VERSION.SDK_INT >= 33)
                }
                assertTrue("Changing the setting without owned targets creates no network rules",
                    FreezeFirewall.tracked(context).isEmpty())
            }
        } finally {
            if (holdingLock) FirewallUtils.stateLock.unlock(lockOwner)
            runBlocking { assertTrue(FreezeFirewall.requestAutomaticEnabled(context, original).await()) }
            if (!present) assertTrue(savedFirewall.edit().remove(FreezeFirewall.KEY_AUTOMATIC_ENABLED).commit())
        }
    }

    @Test fun refreezePreferencesSurviveRecreation() = withUnlockedHail {
        val original = PrivacyRuntime.settings(context)
        try {
            PrivacyRuntime.setRefreezeOnLeave(context, false)
            PrivacyRuntime.setRefreezeDelay(context, 10)
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                hostItem(R.id.nav_privacy).click()
                if (Build.VERSION.SDK_INT < 30) {
                    scrollTo(By.textContains(context.getString(R.string.privacy_refreeze_enabled)))
                    assertTrue(switchMatches(R.string.privacy_refreeze_enabled, checked = false, enabled = false))
                    return@use
                }
                scrollTo(By.textContains(context.getString(R.string.privacy_refreeze_enabled)))
                assertFalse("Delay is hidden while refreezing is off",
                    device.hasObject(By.textContains(context.getString(R.string.privacy_refreeze_delay))))
                clickSwitch(R.string.privacy_refreeze_enabled, checkedBeforeClick = false)
                waitFor("The refreeze switch writes its real setting") { PrivacyRuntime.settings(context).refreezeOnLeave }
                scrollTo(By.textContains(context.getString(R.string.privacy_refreeze_delay)))
                val input = scrollTo(By.clazz("android.widget.EditText"))
                input.click()
                input.text = "0"
                waitFor("Invalid input is identified inline") {
                    device.hasObject(By.textContains(context.getString(R.string.privacy_delay_range)))
                }
                assertEquals("Invalid input must not alter the saved delay", 10, PrivacyRuntime.settings(context).delaySeconds)
                input.text = "23"
                waitFor("Valid delay saves immediately without a dialog or Save action") {
                    PrivacyRuntime.settings(context).delaySeconds == 23
                }
                assertFalse(device.hasObject(By.text(context.getString(R.string.privacy_save))))
                scenario.onActivity { activity ->
                    activity.currentFocus?.clearFocus()
                    WindowCompat.getInsetsController(activity.window, activity.window.decorView)
                        .hide(WindowInsetsCompat.Type.ime())
                }
                scenario.recreate()
                waitFor("Both refreeze preferences survive activity recreation") {
                    PrivacyRuntime.settings(context).let { it.refreezeOnLeave && it.delaySeconds == 23 }
                }
                scrollTo(By.textContains(context.getString(R.string.privacy_refreeze_delay)))
                assertTrue(scrollTo(By.clazz("android.widget.EditText")).text.contains("23"))
                clickSwitch(R.string.privacy_refreeze_enabled, checkedBeforeClick = true, upwards = true)
                waitFor("The recreated refreeze switch remains connected") { !PrivacyRuntime.settings(context).refreezeOnLeave }
                waitFor("Disabling refreeze collapses its delay without deleting the saved value") {
                    !device.hasObject(By.textContains(context.getString(R.string.privacy_refreeze_delay)))
                }
                assertEquals(23, PrivacyRuntime.settings(context).delaySeconds)
                assertNoDashboardActions()
            }
        } finally {
            PrivacyRuntime.setRefreezeOnLeave(context, original.refreezeOnLeave)
            PrivacyRuntime.setRefreezeDelay(context, original.delaySeconds)
        }
    }

    @Test fun aboutRemainsReachableUnderSettingsAndUpReturnsToSettings() = withUnlockedHail {
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            hostItem(R.id.nav_settings).click()
            awaitText(R.string.title_about).click()
            waitFor("About is reachable from Settings") {
                var about = false
                scenario.onActivity { about = controller(it).currentDestination?.id == R.id.nav_about }
                about
            }
            val up = context.getString(androidx.appcompat.R.string.abc_action_bar_up_description)
            requireNotNull(device.wait(Until.findObject(By.desc(up)), 10_000)).click()
            waitFor("About toolbar Up returns to Settings") {
                var settings = false
                scenario.onActivity { settings = controller(it).currentDestination?.id == R.id.nav_settings }
                settings
            }
        }
    }

    @Test fun unavailableProfileMetadataRemainsUnknown() {
        val unavailable = object : ContextWrapper(context) {
            override fun getApplicationContext(): Context = this
            override fun getSystemService(name: String): Any? = when (name) {
                Context.USER_SERVICE -> null
                else -> super.getSystemService(name)
            }
        }
        val profile = AndroidProfileBridge.snapshot(unavailable)
        assertNull("A missing profile read is not zero profiles", profile.accessibleProfileCount)
        assertNull("A missing managed-profile read is not personal-profile proof", profile.currentProfileManaged)
        assertEquals(Build.VERSION.SDK_INT >= 35, profile.privateSpacePlatformAvailable)
    }

    @Test fun settingsReviewsResolveOnlySystemActivitiesAndDoNotChangeAccess() {
        val launches = mutableListOf<Intent>()
        val capturing = object : ContextWrapper(context) {
            override fun startActivity(intent: Intent) { launches.add(Intent(intent)) }
        }
        val allowed = setOf(
            Settings.ACTION_USAGE_ACCESS_SETTINGS, Settings.ACTION_ACCESSIBILITY_SETTINGS,
            Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS, Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
            Settings.ACTION_SECURITY_SETTINGS, Settings.ACTION_PRIVACY_SETTINGS, Settings.ACTION_SYNC_SETTINGS,
            Settings.ACTION_MANAGE_APPLICATIONS_SETTINGS, Settings.ACTION_WIRELESS_SETTINGS, Settings.ACTION_SETTINGS
        )
        for (destination in PrivacySettingsDestination.entries) {
            launches.clear()
            val target = if (destination == PrivacySettingsDestination.APP_DETAILS) context.packageName else null
            if ((destination == PrivacySettingsDestination.PRIVATE_SPACE && Build.VERSION.SDK_INT < 35) ||
                (destination == PrivacySettingsDestination.PRIVATE_DNS && Build.VERSION.SDK_INT < 28)) {
                assertFalse(PrivacySettings.open(capturing, destination))
                assertTrue(launches.isEmpty())
                continue
            }
            assertTrue("A public settings handoff or generic fallback is available for $destination",
                PrivacySettings.open(capturing, destination, target))
            val intent = launches.single()
            assertTrue("Only review actions may be launched: ${intent.action}", intent.action in allowed)
            assertNotNull("Settings destination must be resolved explicitly", intent.component)
            @Suppress("DEPRECATION")
            val activity = context.packageManager.getActivityInfo(requireNotNull(intent.component), 0)
            assertTrue(activity.exported)
            assertTrue(activity.applicationInfo.flags and
                (ApplicationInfo.FLAG_SYSTEM or ApplicationInfo.FLAG_UPDATED_SYSTEM_APP) != 0)
            assertNull("Permission/consent extras must not accompany a settings handoff", intent.extras)
            if (intent.action == Settings.ACTION_APPLICATION_DETAILS_SETTINGS) {
                assertEquals(Uri.fromParts("package", context.packageName, null), intent.data)
            } else assertNull("Generic review activities receive no arbitrary package payload", intent.data)
        }
        val rejecting = object : ContextWrapper(context) {
            override fun startActivity(intent: Intent) { throw SecurityException("Unavailable in this test profile") }
        }
        assertFalse("An unavailable settings activity must not be reported as opened",
            PrivacySettings.open(rejecting, PrivacySettingsDestination.USAGE_ACCESS))
    }

    private fun withUnlockedHail(action: () -> Unit) {
        assumeTrue("Navigation tests change only disposable CI biometric UI settings",
            InstrumentationRegistry.getArguments().getString("hailCiFixtures") == "true")
        val preferences = PreferenceManager.getDefaultSharedPreferences(context)
        val present = preferences.contains(HailData.BIOMETRIC_LOGIN)
        val value = preferences.getBoolean(HailData.BIOMETRIC_LOGIN, false)
        preferences.edit().putBoolean(HailData.BIOMETRIC_LOGIN, false).commit()
        try { action() } finally {
            preferences.edit().apply {
                if (present) putBoolean(HailData.BIOMETRIC_LOGIN, value) else remove(HailData.BIOMETRIC_LOGIN)
            }.commit()
            device.pressHome()
        }
    }

    private fun controller(activity: MainActivity) =
        (activity.supportFragmentManager.findFragmentById(R.id.nav_host_fragment) as NavHostFragment).navController

    private fun capture(scenario: ActivityScenario<MainActivity>, name: String, readableText: List<Int> = emptyList()) {
        val directory = File(requireNotNull(context.getExternalFilesDir(null)), "verification-privacy").apply { mkdirs() }
        // A semantic node may exist while its text is clipped below the LazyColumn viewport.
        // Settle the full raw bounds before capturing; never retry a failed contrast assertion.
        val textBounds = settledReadableBounds(scenario, readableText)
        scenario.onActivity { activity ->
            val view = activity.window.decorView
            assertTrue(view.width > 0 && view.height > 0)
            assertTrue(activity.window.attributes.flags and WindowManager.LayoutParams.FLAG_SECURE != 0)
            // Render this disposable CI view; never disable production FLAG_SECURE for screenshots.
            val bitmap = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
            try {
                view.draw(Canvas(bitmap))
                File(directory, "api-${Build.VERSION.SDK_INT}-$name.png").outputStream().use {
                    assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it))
                }
                // Preserve the actual screen even when the requested text could not be positioned.
                assertTrue("Requested text must be fully visible and settled: " +
                    readableText.joinToString { "${context.getString(it)}=${textBounds.bounds[it]}" } +
                    "; content viewport=${textBounds.viewport}", textBounds.settled)
                val location = IntArray(2).also(view::getLocationOnScreen)
                for ((resource, screenBounds) in textBounds.bounds) {
                    val bounds = Rect(screenBounds).apply { offset(-location[0], -location[1]) }
                    assertTrue("Text must be inside the captured view", bounds.intersect(0, 0, bitmap.width, bitmap.height))
                    assertReadableText(bitmap, bounds, context.getString(resource))
                }
            } finally {
                bitmap.recycle()
            }
        }
    }

    private data class ReadableCaptureBounds(val viewport: Rect, val bounds: Map<Int, Rect>, val settled: Boolean)

    private fun settledReadableBounds(
        scenario: ActivityScenario<MainActivity>, resources: List<Int>,
        requireVisible: Boolean = false, initiallyUpwards: Boolean = false
    ): ReadableCaptureBounds {
        if (resources.isEmpty()) return ReadableCaptureBounds(Rect(), emptyMap(), true)
        val labels = resources.associateWith(context::getString)
        val deadline = SystemClock.elapsedRealtime() + 15_000
        var previous: Pair<Rect, Map<Int, Rect>>? = null
        var settledSamples = 0
        var last = ReadableCaptureBounds(Rect(), emptyMap(), false)
        do {
            val viewport = Rect()
            scenario.onActivity { activity ->
                activity.findViewById<android.view.View>(R.id.nav_host_fragment).getGlobalVisibleRect(viewport)
            }
            val bounds = rawTextBounds(labels)
            val visibleBounds = if (requireVisible) rawTextBounds(labels, visibleOnly = true) else bounds
            last = ReadableCaptureBounds(viewport, bounds, false)
            val fullyVisible = !viewport.isEmpty && resources.all { id ->
                bounds[id]?.let { !it.isEmpty && viewport.contains(it) } == true &&
                    visibleBounds[id]?.let { !it.isEmpty && viewport.contains(it) } == true
            }
            if (fullyVisible) {
                val geometry = viewport to bounds
                settledSamples = if (previous == geometry) settledSamples + 1 else 1
                if (settledSamples >= 3) return last.copy(settled = true)
                previous = geometry
            } else {
                previous = null
                settledSamples = 0
                if (!viewport.isEmpty) {
                    // The actual content viewport excludes the app bar and bottom navigation.
                    val above = bounds.values.any { it.top < viewport.top }
                    val below = bounds.values.any { it.bottom > viewport.bottom }
                    val upwards = when {
                        above && !below -> true
                        below && !above -> false
                        else -> initiallyUpwards
                    }
                    // Short, slow drags stay within the viewport and avoid flinging
                    // past a compact row before its entire description can be exposed.
                    val high = viewport.top + viewport.height() * 3 / 8
                    val low = viewport.top + viewport.height() * 5 / 8
                    device.swipe(viewport.centerX(), if (upwards) high else low,
                        viewport.centerX(), if (upwards) low else high, 50)
                }
            }
            instrumentation.waitForIdleSync()
            // Sample across rendered frames; a single accessibility lookup can precede scrolling.
            SystemClock.sleep(75)
        } while (SystemClock.elapsedRealtime() < deadline)
        return last
    }

    @Suppress("DEPRECATION")
    private fun rawTextBounds(labels: Map<Int, String>, visibleOnly: Boolean = false): Map<Int, Rect> {
        val root = instrumentation.uiAutomation.rootInActiveWindow ?: return emptyMap()
        val nodes = mutableListOf(root)
        val bounds = mutableMapOf<Int, Rect>()
        try {
            if (root.packageName?.toString() != context.packageName) return emptyMap()
            var index = 0
            var childReads = 0
            while (index < nodes.size) {
                val node = nodes[index++]
                // A clipped node can be marked invisible but still tells us which way to scroll.
                val text = node.text?.toString().orEmpty()
                for ((id, label) in labels) if (text.contains(label) && (!visibleOnly || node.isVisibleToUser)) {
                    val raw = Rect().also(node::getBoundsInScreen)
                    val existing = bounds[id]
                    if (!raw.isEmpty && (existing == null ||
                        raw.width().toLong() * raw.height() < existing.width().toLong() * existing.height())) {
                        bounds[id] = raw
                    }
                }
                val count = node.childCount
                if (childReads + count > 1_024) return emptyMap()
                childReads += count
                repeat(count) { node.getChild(it)?.let(nodes::add) }
            }
            return bounds
        } finally {
            nodes.forEach { it.recycle() }
        }
    }

    private fun assertReadableText(bitmap: Bitmap, bounds: Rect, text: String) {
        val colors = HashMap<Int, Int>()
        for (y in bounds.top until bounds.bottom) for (x in bounds.left until bounds.right) {
            val opaque = bitmap.getPixel(x, y) or Color.BLACK
            colors[opaque] = (colors[opaque] ?: 0) + 1
        }
        val background = requireNotNull(colors.maxByOrNull { it.value }).key
        // Background dominates each plain Text rectangle; count genuinely contrasting glyph
        // pixels instead of matching exact RGB values, font rasterization or screenshot bytes.
        // Black text on the previous nearly-black background has no qualifying pixels.
        val readablePixels = colors.entries.sumOf { (color, count) ->
            if (ColorUtils.calculateContrast(color, background) >= 4.5) count else 0
        }
        assertTrue("Text lacks readable contrast against its rendered background: $text ($readablePixels pixels)",
            readablePixels >= 8)
    }

    private fun hostItem(id: Int): UiObject2 = requireNotNull(device.wait(Until.findObject(
        By.res(context.packageName, context.resources.getResourceEntryName(id))), 12_000))

    private fun awaitText(id: Int): UiObject2 = requireNotNull(device.wait(Until.findObject(
        By.textContains(context.getString(id))), 12_000))

    private fun assertNoDashboardActions() {
        for (removed in listOf("Refresh status", "Verify firewall now", "Recheck saved protection",
            "Activate lockdown", "Release lockdown", "Add lockdown widget", "Open network settings",
            "Open security settings", "Open profile settings", "Review system privacy",
            "Firewall verification", "Android Private DNS", "Android profile isolation",
            "Protection boundaries", "Permission auditor")) {
            assertFalse("Privacy must contain settings, not the removed dashboard action: $removed",
                device.hasObject(By.textContains(removed)))
        }
    }

    @Suppress("DEPRECATION")
    private fun switchMatches(labelId: Int, checked: Boolean, enabled: Boolean = true): Boolean {
        val node = findSwitch(context.getString(labelId), checked, enabled) ?: return false
        node.recycle()
        return true
    }

    private fun scrollTo(selector: BySelector, upwards: Boolean = false): UiObject2 {
        repeat(28) {
            device.wait(Until.findObject(selector), 1_000)?.let { return it }
            val high = device.displayHeight / 4
            val low = device.displayHeight * 3 / 4
            device.swipe(device.displayWidth / 2, if (upwards) high else low,
                device.displayWidth / 2, if (upwards) low else high, 20)
        }
        error("Privacy content was not reachable: $selector")
    }

    @Suppress("DEPRECATION")
    private fun clickSwitch(labelId: Int, checkedBeforeClick: Boolean, upwards: Boolean = false) {
        val label = context.getString(labelId)
        scrollTo(By.textContains(label), upwards)
        // Resolve the live preference row after scrolling and use its accessibility action.
        // This also handles titles merged with their explanatory summary by Compose.
        var control: AccessibilityNodeInfo? = null
        waitFor("The enabled $label switch renders checked=$checkedBeforeClick") {
            control = findSwitch(label, checkedBeforeClick)
            control != null
        }
        val node = requireNotNull(control)
        try {
            assertTrue("The live switch accepts its accessibility click",
                node.performAction(AccessibilityNodeInfo.ACTION_CLICK))
        } finally {
            node.recycle()
        }
    }

    @Suppress("DEPRECATION")
    private fun findSwitch(label: String, checked: Boolean, enabled: Boolean = true): AccessibilityNodeInfo? {
        val root = instrumentation.uiAutomation.rootInActiveWindow ?: return null
        val nodes = mutableListOf(root)
        try {
            if (root.packageName?.toString() != context.packageName) return null
            // Compose's provider does not implement findAccessibilityNodeInfosByText.
            // Traverse its current virtual children, just as UiAutomator does.
            var index = 0
            var childReads = 0
            while (index < nodes.size) {
                val parent = nodes[index++]
                val count = parent.childCount
                if (childReads + count > 1_024) return null
                childReads += count
                repeat(count) { parent.getChild(it)?.let(nodes::add) }
            }
            for (text in nodes.filter { it.text?.toString()?.contains(label) == true && it.isVisibleToUser }) {
                // Compose may merge the label into the toggle or expose it as a child.
                var candidate = AccessibilityNodeInfo.obtain(text)
                while (true) {
                    if (candidate.packageName?.toString() == context.packageName &&
                        candidate.windowId == root.windowId && candidate.isVisibleToUser && candidate.isEnabled == enabled &&
                        candidate.isCheckable && candidate.isChecked == checked && (!enabled || candidate.isClickable &&
                        candidate.actionList.any { it.id == AccessibilityNodeInfo.ACTION_CLICK })) return candidate
                    val parent = candidate.parent
                    candidate.recycle()
                    if (parent == null) break
                    candidate = parent
                }
            }
        } finally {
            nodes.forEach { it.recycle() }
        }
        return null
    }

    private fun waitFor(message: String, predicate: () -> Boolean) {
        val deadline = SystemClock.elapsedRealtime() + 15_000
        do {
            if (predicate()) return
            SystemClock.sleep(75)
        } while (SystemClock.elapsedRealtime() < deadline)
        fail(message)
    }
}
