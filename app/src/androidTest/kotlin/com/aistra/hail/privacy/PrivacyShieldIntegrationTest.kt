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
import androidx.navigation.fragment.NavHostFragment
import androidx.core.graphics.ColorUtils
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
import com.aistra.hail.app.HailData
import com.aistra.hail.firewall.privacy.PrivacyEnforcementCoordinator
import com.aistra.hail.ui.main.MainActivity
import com.aistra.hail.ui.privacy.PrivacyShieldFragment
import com.google.android.material.navigation.NavigationBarView
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/** Reads real package metadata and exercises navigation; never grants access or applies a policy. */
@RunWith(AndroidJUnit4::class)
class PrivacyShieldIntegrationTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val device = UiDevice.getInstance(instrumentation)

    @Test fun privacyTabShowsProtectionControlsWithoutAnAuditor() = withUnlockedHail {
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            hostItem(R.id.nav_privacy).click()
            awaitText(R.string.privacy_permission_boundary)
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
            capture(scenario, "protection", listOf(R.string.privacy_shield_subtitle, R.string.privacy_permission_boundary))
            if (Build.VERSION.SDK_INT >= 33) {
                scrollTo(By.text(context.getString(R.string.privacy_verify_now)))
                scrollTo(By.text(context.getString(R.string.privacy_guard_enabled)))
            } else {
                scrollTo(By.text(context.getString(R.string.privacy_firewall_unavailable)))
                assertFalse(device.hasObject(By.text(context.getString(R.string.privacy_verify_now))))
            }
            assertFalse(device.hasObject(By.text("Permission auditor")))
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
        val original = PrivacyEnforcementCoordinator.snapshot(context).launchGuardEnabled
        try {
            PrivacyEnforcementCoordinator.setLaunchGuardEnabled(context, false)
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                hostItem(R.id.nav_privacy).click()
                if (Build.VERSION.SDK_INT < 33) {
                    scrollTo(By.text(context.getString(R.string.privacy_firewall_unavailable)))
                    scenario.recreate()
                    scrollTo(By.text(context.getString(R.string.privacy_firewall_unavailable)))
                    assertFalse(device.hasObject(By.text(context.getString(R.string.privacy_guard_enabled))))
                    assertFalse(PrivacyEnforcementCoordinator.snapshot(context).launchGuardEnabled)
                    return@use
                }
                launchGuardControl(expectedChecked = false).click()
                waitFor("The switch writes the real launch guard preference") {
                    PrivacyEnforcementCoordinator.snapshot(context).launchGuardEnabled
                }
                scenario.recreate()
                waitFor("Privacy destination survives recreation") {
                    var restored = false
                    scenario.onActivity { restored = controller(it).currentDestination?.id == R.id.nav_privacy }
                    restored
                }
                assertTrue(PrivacyEnforcementCoordinator.snapshot(context).launchGuardEnabled)
                launchGuardControl(expectedChecked = true).click()
                waitFor("The recreated switch controls the real preference") {
                    !PrivacyEnforcementCoordinator.snapshot(context).launchGuardEnabled
                }
            }
        } finally {
            PrivacyEnforcementCoordinator.setLaunchGuardEnabled(context, original)
        }
    }

    @Test fun privateDnsCardUsesAndroidSettingsWithoutATunnel() = withUnlockedHail {
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            hostItem(R.id.nav_privacy).click()
            scrollTo(By.text(context.getString(R.string.privacy_private_dns_managed)))
            scrollTo(By.text(context.getString(if (Build.VERSION.SDK_INT >= 28)
                R.string.privacy_open_network_settings else R.string.privacy_private_dns_older)))
            scrollTo(By.text(context.getString(R.string.privacy_dns_filtering_scope)))
            assertFalse(device.hasObject(By.text("Enable encrypted DNS tunnel")))
            assertFalse(device.hasObject(By.text("Block tracker DNS requests")))
            try {
                Class.forName("com.aistra.hail.firewall.privacy.network.NetworkPrivacy", false, context.classLoader)
                fail("A Hail DNS service must not remain packaged behind the Android settings card")
            } catch (_: ClassNotFoundException) {
                // DNS remains an Android-managed setting; there is no hidden Hail tunnel.
            }
            scenario.recreate()
            scrollTo(By.text(context.getString(R.string.privacy_private_dns_managed)), upwards = true)
            capture(scenario, "android-dns-settings")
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
        // Semantic text bounds avoid fixed coordinates and work with wrapping, density and locale.
        val textBounds = readableText.associateWith { Rect(awaitText(it).visibleBounds) }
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
                val location = IntArray(2).also(view::getLocationOnScreen)
                for ((resource, screenBounds) in textBounds) {
                    val bounds = Rect(screenBounds).apply { offset(-location[0], -location[1]) }
                    assertTrue("Text must be inside the captured view", bounds.intersect(0, 0, bitmap.width, bitmap.height))
                    assertReadableText(bitmap, bounds, context.getString(resource))
                }
            } finally {
                bitmap.recycle()
            }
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
        By.text(context.getString(id))), 12_000))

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

    // A LazyColumn can expose a text node while it is clipped at the edge.
    // Target the actual enabled/checkable row, and click only in the safe viewport.
    private fun launchGuardControl(expectedChecked: Boolean): UiObject2 {
        val selector = By.text(context.getString(R.string.privacy_guard_enabled))
        val height = device.displayHeight
        val minHeight = (32 * context.resources.displayMetrics.density).toInt()
        repeat(28) {
            var control = device.wait(Until.findObject(selector), 1_000)
            while (control != null && !control.isCheckable) control = control.parent
            val bounds = control?.visibleBounds
            if (control != null && bounds != null && control.isEnabled && control.isClickable &&
                control.isChecked == expectedChecked && bounds.height() >= minHeight &&
                bounds.centerY() in (height / 5)..(height * 3 / 4)) return control
            val upwards = bounds != null && bounds.centerY() < height / 5
            device.swipe(device.displayWidth / 2, if (upwards) height / 3 else height * 2 / 3,
                device.displayWidth / 2, if (upwards) height * 2 / 3 else height / 3, 25)
            device.waitForIdle()
        }
        error("The launch guard switch was not reachable in its expected state: $expectedChecked")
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
