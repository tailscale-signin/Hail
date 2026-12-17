package com.aistra.hail.ui.apps

import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.os.Build
import android.os.SystemClock
import android.provider.Settings
import android.util.Log
import android.widget.EditText
import android.widget.FrameLayout
import androidx.preference.PreferenceManager
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.runner.lifecycle.ActivityLifecycleCallback
import androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry
import androidx.test.runner.lifecycle.Stage
import androidx.test.uiautomator.By
import androidx.test.uiautomator.BySelector
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.Until
import com.aistra.hail.R
import com.aistra.hail.app.AppManager
import com.aistra.hail.app.AppInfo
import com.aistra.hail.app.FreezeResult
import com.aistra.hail.app.HailApi
import com.aistra.hail.app.HailData
import com.aistra.hail.ui.main.MainActivity
import com.aistra.hail.ui.api.InternalActionActivity
import com.aistra.hail.ui.home.HomeRow
import com.aistra.hail.ui.home.PagerAdapter
import com.aistra.hail.utils.HPackages
import com.aistra.hail.utils.HShizuku
import com.aistra.hail.utils.PackageLookup
import com.aistra.hail.utils.DisableObservation
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import rikka.shizuku.Shizuku
import java.util.regex.Pattern
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

@RunWith(AndroidJUnit4::class)
class SystemAppsTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val ctx = instrumentation.targetContext
    private val device = UiDevice.getInstance(instrumentation)
    private val prefs = PreferenceManager.getDefaultSharedPreferences(ctx)
    private val pm = ctx.packageManager

    private fun fixture(): ApplicationInfo {
        assumeTrue(InstrumentationRegistry.getArguments().getString("hailCiFixtures") == "true")
        return listOf("com.android.deskclock", "com.android.calculator2", "com.android.gallery3d")
            .mapNotNull { HPackages.getApplicationInfoOrNull(it) }
            .first { HPackages.isSystemApp(it) && it.enabled && it.flags and ApplicationInfo.FLAG_INSTALLED != 0 }
    }

    private fun await(selector: BySelector) = requireNotNull(device.wait(Until.findObject(selector), 12_000)) {
        val labels = device.findObjects(By.text(Pattern.compile(".+"))).take(20).map { it.text }
        val actions = device.findObjects(By.desc(Pattern.compile(".+"))).take(12).map { it.contentDescription }
        "Missing $selector in ${device.currentPackageName}. Labels $labels. Actions $actions"
    }

    private fun waitFor(message: String, predicate: () -> Boolean) {
        val end = SystemClock.elapsedRealtime() + 12_000
        while (!predicate() && SystemClock.elapsedRealtime() < end) SystemClock.sleep(100)
        assertTrue(message, predicate())
    }

    private fun text(id: Int) = By.text(ctx.getString(id))

    private fun shell(command: String): String = ParcelFileDescriptor.AutoCloseInputStream(
        instrumentation.uiAutomation.executeShellCommand(command)).bufferedReader().use { it.readText().trim() }

    private fun openToolbarItem(id: String, title: Int) {
        val description = ctx.getString(title)
        val button = device.wait(Until.findObject(By.desc(description)), 2_000)
            ?: device.findObject(By.res(ctx.packageName, id))
        if (button != null) {
            button.click()
        } else {
            await(By.desc(ctx.getString(androidx.appcompat.R.string.abc_action_menu_overflow_description))).click()
            await(text(title)).click()
        }
    }

    private fun searchForApp(scenario: ActivityScenario<MainActivity>, pkg: String): BySelector {
        openToolbarItem("action_search", R.string.action_search)
        scenario.onActivity { activity ->
            activity.findViewById<EditText>(androidx.appcompat.R.id.search_src_text).setText(pkg)
        }
        return By.res(ctx.packageName, "app_name").textContains(
            pm.getApplicationInfo(pkg, PackageManager.MATCH_UNINSTALLED_PACKAGES).loadLabel(pm).toString())
    }

    private fun selectShizukuDisable() {
        await(By.res(ctx.packageName, "nav_settings")).click()
        await(text(R.string.working_mode)).click()
        await(text(R.string.mode_shizuku_disable)).click()
        if (Shizuku.checkSelfPermission() != PackageManager.PERMISSION_GRANTED) {
            await(By.pkg("moe.shizuku.privileged.api").text(Pattern.compile("Allow all the time", Pattern.CASE_INSENSITIVE))).click()
        }
        waitFor("Hail saved the authorized Shizuku mode") { HailData.workingMode == HailData.MODE_SHIZUKU_DISABLE }
        assertEquals(2000, Shizuku.getUid())
    }

    private fun withAppFilters(showSystem: Boolean, run: (ApplicationInfo) -> Unit) {
        val info = fixture()
        val oldMode = prefs.getString(HailData.WORKING_MODE, null)
        val filterKeys = listOf(HailData.FILTER_SYSTEM_APPS, HailData.FILTER_USER_APPS,
            HailData.FILTER_FROZEN_APPS, HailData.FILTER_UNFROZEN_APPS)
        val oldFilters = prefs.all.filterKeys { it in filterKeys }
        prefs.edit().putString(HailData.WORKING_MODE, HailData.MODE_DEFAULT)
            .apply { filterKeys.forEach { remove(it) } }
            .putBoolean(HailData.FILTER_SYSTEM_APPS, showSystem)
            .putBoolean(HailData.FILTER_USER_APPS, !showSystem).commit()
        try {
            run(info)
        } finally {
            prefs.edit().putString(HailData.WORKING_MODE, oldMode).apply {
                filterKeys.forEach { key ->
                    if (key in oldFilters) putBoolean(key, oldFilters[key] as Boolean) else remove(key)
                }
            }.commit()
            device.pressHome()
        }
    }

    @Test fun idleModeOpensAndroidSettingsForTheSelectedSystemApp() {
        withAppFilters(false) { info ->
            val pkg = info.packageName
            val oldSetting = pm.getApplicationEnabledSetting(pkg)
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                await(By.res(ctx.packageName, "nav_apps")).click()
                openToolbarItem("action_apps_filter", R.string.filter_by)
                await(text(R.string.filter_system_apps)).click()
                await(searchForApp(scenario, pkg)).longClick()
                await(text(R.string.disable_in_settings)).click()
                val details = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", pkg, null))
                val settingsPkg = requireNotNull(details.resolveActivity(pm)).packageName
                await(By.pkg(settingsPkg).text(info.loadLabel(pm).toString()))
                assertEquals(oldSetting, pm.getApplicationEnabledSetting(pkg))
            }
        }
    }

    @Test fun disablesAndEnablesAPreinstalledAppWithShizukuPermission() = withAppFilters(true) { info ->
        val pkg = info.packageName
        val oldSetting = pm.getApplicationEnabledSetting(pkg)
        val wasChecked = HailData.isChecked(pkg)
        try {
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                selectShizukuDisable()
                val packageService = HShizuku.Packages()
                assertTrue(packageService.applications().any { it.packageName == pkg })
                assertEquals(true, packageService.find(pkg)?.installed)
                runBlocking {
                    for (disable in listOf(true, false)) {
                        val result = AppManager.changeFrozen(listOf(pkg), disable)
                        assertEquals(AppManager.resultMessage(result, disable), setOf(pkg), result.changed)
                        val expected = if (disable) PackageManager.COMPONENT_ENABLED_STATE_DISABLED_USER else PackageManager.COMPONENT_ENABLED_STATE_ENABLED
                        assertEquals(expected, pm.getApplicationEnabledSetting(pkg))
                        assertEquals(expected, packageService.setting(pkg))
                    }
                }
                await(By.res(ctx.packageName, "nav_apps")).click()
                val row = searchForApp(scenario, pkg)
                await(row).longClick()
                await(text(R.string.disable_app)).click()
                waitFor("Android disabled $pkg for this user") {
                    pm.getApplicationEnabledSetting(pkg) == PackageManager.COMPONENT_ENABLED_STATE_DISABLED_USER
                }
                device.waitForIdle()
                assertFalse("A successful disable must not open a result dialog", device.hasObject(By.res("android", "button1")))
                await(row).longClick()
                await(text(R.string.enable_app)).click()
                waitFor("Android enabled $pkg again") {
                    pm.getApplicationEnabledSetting(pkg) == PackageManager.COMPONENT_ENABLED_STATE_ENABLED
                }
                assertEquals(wasChecked, HailData.isChecked(pkg))
                val saved = HailData.checkedList.toList()
                try {
                    scenario.onActivity {
                        HailData.checkedList.clear()
                        HailData.checkedList.add(AppInfo(pkg))
                        prefs.edit().putString(HailData.WORKING_MODE, HailData.MODE_DEFAULT).commit()
                    }
                    await(By.res(ctx.packageName, "nav_home")).click()
                    await(By.res(ctx.packageName, "app_name").text(info.loadLabel(pm).toString())).longClick()
                    await(text(R.string.package_status_controls)).click()
                    await(text(R.string.disable_with_shizuku)).click()
                    waitFor("Home disabled the package for this user") { pm.getApplicationEnabledSetting(pkg) == PackageManager.COMPONENT_ENABLED_STATE_DISABLED_USER }
                    await(text(R.string.enable_with_shizuku)).click()
                    waitFor("Home enabled the package again") { pm.getApplicationEnabledSetting(pkg) == PackageManager.COMPONENT_ENABLED_STATE_ENABLED }
                    assertEquals(HailData.MODE_DEFAULT, HailData.workingMode)
                    device.pressBack()
                } finally {
                    scenario.onActivity { HailData.checkedList.clear(); HailData.checkedList.addAll(saved) }
                }
                Log.i("HailSystemApp", "Disabled and re-enabled preinstalled $pkg through Shizuku shell")
            }
        } finally {
            val reset = if (oldSetting == PackageManager.COMPONENT_ENABLED_STATE_DEFAULT) "default-state" else "enable"
            ParcelFileDescriptor.AutoCloseInputStream(instrumentation.uiAutomation
                .executeShellCommand("pm $reset --user ${HPackages.myUserId} $pkg")).use { it.readBytes() }
        }
    }

    @Test fun storesAnExplicitDisableForAManifestDisabledApp() = withAppFilters(true) {
        val pkg = "com.aistra.hail.testfixture.dormant"
        val info = requireNotNull(HPackages.getApplicationInfoOrNull(pkg, HPackages.INSTALLED_FOR_USER))
        val saved = HailData.checkedList.toList()
        assertFalse(info.enabled)
        assertEquals(PackageManager.COMPONENT_ENABLED_STATE_DEFAULT, pm.getApplicationEnabledSetting(pkg))
        try {
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                selectShizukuDisable()
                scenario.onActivity { HailData.checkedList.clear(); HailData.checkedList.add(AppInfo(pkg)) }
                await(By.res(ctx.packageName, "nav_home")).click()
                await(By.res(ctx.packageName, "app_name").textContains(info.loadLabel(pm).toString())).longClick()
                await(text(R.string.package_status_controls)).click()
                await(By.res(ctx.packageName, "report").textContains(ctx.getString(R.string.package_manifest_disabled)))
                assertTrue(await(By.res(ctx.packageName, "enable_instead")).isEnabled)
                await(text(R.string.apply_explicit_disable)).click()
                waitFor("Android stored the explicit disable over the manifest default") {
                    pm.getApplicationEnabledSetting(pkg) == PackageManager.COMPONENT_ENABLED_STATE_DISABLED_USER
                }
                await(By.res(ctx.packageName, "package_action").text(ctx.getString(R.string.enable_app)).enabled(true)).click()
                waitFor("Android enabled the manifest-disabled app") {
                    pm.getApplicationEnabledSetting(pkg) == PackageManager.COMPONENT_ENABLED_STATE_ENABLED
                }
            }
        } finally {
            shell("pm default-state --user ${HPackages.myUserId} $pkg")
            instrumentation.runOnMainSync { HailData.checkedList.clear(); HailData.checkedList.addAll(saved) }
        }
    }

    @Test fun launcherlessSystemComponentKeepsStateAndIgnoresLaunchTaps() = withAppFilters(true) { companion ->
        val info = listOf("com.android.dreams.basic", "com.android.printspooler")
            .mapNotNull { HPackages.getApplicationInfoOrNull(it, HPackages.INSTALLED_FOR_USER) }
            .first { HPackages.isSystemApp(it) && HPackages.hasLauncherActivity(it.packageName) == false }
        val pkg = info.packageName
        val companionPkg = companion.packageName
        val initial = listOf(pkg, companionPkg).associateWith(pm::getApplicationEnabledSetting)
        val saved = HailData.checkedList.toList()
        val originalBiometric = HailData.biometricLogin
        val label = info.loadLabel(pm).toString()
        prefs.edit().putBoolean(HailData.BIOMETRIC_LOGIN, false).commit()
        try {
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                selectShizukuDisable()
                val mode = HailData.MODE_SHIZUKU_DISABLE
                fun assertInstalledState(frozen: Boolean) {
                    val lookup = PackageLookup(mode)
                    assertEquals(true, lookup.find(pkg)?.installed)
                    assertEquals(true, lookup.fromInventory(pkg)?.installed)
                    assertEquals(true, lookup.all(includeRetainedSystem = true)[pkg]?.installed)
                    assertEquals(if (frozen) AppInfo.State.FROZEN else AppInfo.State.UNFROZEN,
                        AppManager.state(lookup.fromInventory(pkg), mode))
                    assertEquals(false, HPackages.hasLauncherActivity(pkg))
                    val settingBefore = pm.getApplicationEnabledSetting(pkg)
                    var tagActionCalled = false
                    assertNull(runBlocking {
                        AppManager.prepareLaunch(pkg, mode) { tagActionCalled = true }
                    })
                    assertFalse("A no-launch tap must not run the associated tag action", tagActionCalled)
                    assertEquals(settingBefore, pm.getApplicationEnabledSetting(pkg))
                }
                val enabled = runBlocking { AppManager.changeFrozen(listOf(pkg), false, mode = mode) }
                assertTrue(AppManager.resultMessage(enabled, false), enabled.reachedTarget(pkg, false))
                scenario.onActivity {
                    HailData.checkedList.clear()
                    HailData.checkedList.addAll(listOf(AppInfo(pkg), AppInfo(companionPkg)))
                }
                await(By.res(ctx.packageName, "nav_home")).click()
                val row = By.res(ctx.packageName, "app_name").textContains(label)
                assertInstalledState(frozen = false)
                await(row).click()
                device.waitForIdle()
                assertFalse(device.hasObject(By.res(ctx.packageName, "report")))
                assertFalse(device.hasObject(By.res(ctx.packageName, "action_feedback_message")))
                assertFalse(device.hasObject(By.res(ctx.packageName, "app_availability")))
                assertEquals(ctx.packageName, device.currentPackageName)

                // Explicit long-press management remains available for this installed component.
                await(row).longClick()
                await(text(R.string.package_status_controls)).click()
                await(By.res(ctx.packageName, "report").textContains(ctx.getString(R.string.package_enabled)))
                await(By.res(ctx.packageName, "report").textContains(ctx.getString(R.string.package_no_launcher)))
                await(text(R.string.disable_app)).click()
                waitFor("Android disabled the launcherless component") {
                    pm.getApplicationEnabledSetting(pkg) == PackageManager.COMPONENT_ENABLED_STATE_DISABLED_USER
                }
                await(text(R.string.enable_app))
                device.pressBack()
                assertInstalledState(frozen = true)
                await(row).click()
                device.waitForIdle()
                assertFalse("A frozen component tap must not display a launch error", device.hasObject(text(R.string.activity_not_found)))
                assertFalse(device.hasObject(By.res(ctx.packageName, "action_feedback_message")))
                assertEquals(PackageManager.COMPONENT_ENABLED_STATE_DISABLED_USER, pm.getApplicationEnabledSetting(pkg))

                // An existing private shortcut with a tag must also finish quietly without thawing
                // either the launcherless component or other packages associated with that tag.
                val frozenCompanion = runBlocking { AppManager.changeFrozen(listOf(companionPkg), true, mode = mode) }
                assertTrue(frozenCompanion.reachedTarget(companionPkg, true))
                val tag = HailData.tags.first { it.second == 0 }.first
                val request = HailApi.getIntentForPackage(HailApi.ACTION_LAUNCH, pkg)
                    .putExtra(HailData.KEY_TAG, tag).setClass(ctx, InternalActionActivity::class.java)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                // ApiActivity replaces its incoming Intent with a validated action snapshot.
                // ActivityScenario matches that mutable Intent and loses later lifecycle events;
                // observe the actual launched instance instead, still requiring its destruction.
                val lifecycle = ActivityLifecycleMonitorRegistry.getInstance()
                val launched = AtomicReference<InternalActionActivity?>()
                val destroyed = CountDownLatch(1)
                val observer = ActivityLifecycleCallback { activity, stage ->
                    if (activity is InternalActionActivity) {
                        if (stage == Stage.PRE_ON_CREATE && activity.intent.getStringExtra(HailData.KEY_PACKAGE) == pkg) {
                            launched.compareAndSet(null, activity)
                        }
                        if (activity === launched.get() && stage == Stage.DESTROYED) destroyed.countDown()
                    }
                }
                try {
                    scenario.onActivity {
                        lifecycle.addLifecycleCallback(observer)
                        it.startActivity(request)
                    }
                    assertTrue("The private no-launch action should finish without an error page",
                        destroyed.await(12, TimeUnit.SECONDS))
                } finally {
                    instrumentation.runOnMainSync {
                        lifecycle.removeLifecycleCallback(observer)
                        launched.get()?.takeUnless { it.isDestroyed || it.isFinishing }?.finish()
                    }
                }
                assertEquals(PackageManager.COMPONENT_ENABLED_STATE_DISABLED_USER, pm.getApplicationEnabledSetting(pkg))
                assertEquals(PackageManager.COMPONENT_ENABLED_STATE_DISABLED_USER, pm.getApplicationEnabledSetting(companionPkg))
                await(By.res(ctx.packageName, "nav_home"))
                assertFalse(device.hasObject(text(R.string.action_needs_attention)))

                await(row).longClick()
                await(text(R.string.package_status_controls)).click()
                await(text(R.string.enable_app)).click()
                waitFor("Explicit Enable still restores the launcherless component") {
                    pm.getApplicationEnabledSetting(pkg) == PackageManager.COMPONENT_ENABLED_STATE_ENABLED
                }
                assertInstalledState(frozen = false)
                device.pressBack()
            }
        } finally {
            initial.forEach { (name, setting) ->
                val command = when (setting) {
                    PackageManager.COMPONENT_ENABLED_STATE_DEFAULT -> "default-state"
                    PackageManager.COMPONENT_ENABLED_STATE_DISABLED -> "disable"
                    PackageManager.COMPONENT_ENABLED_STATE_DISABLED_USER -> "disable-user"
                    PackageManager.COMPONENT_ENABLED_STATE_DISABLED_UNTIL_USED -> "disable-until-used"
                    else -> "enable"
                }
                shell("pm $command --user ${HPackages.myUserId} $name")
            }
            prefs.edit().putBoolean(HailData.BIOMETRIC_LOGIN, originalBiometric).commit()
            instrumentation.runOnMainSync { HailData.checkedList.clear(); HailData.checkedList.addAll(saved) }
            device.pressHome()
        }
    }

    @Suppress("unused", "UNUSED_PARAMETER")
    class PartialPackageManager(private val throwAfterDelivery: Boolean) {
        val states = mutableMapOf("applied" to 3, "retry" to 3, "refused" to 3)
        val singleCalls = mutableListOf<String>()
        var batchCalls = 0

        fun getApplicationEnabledSetting(pkg: String, userId: Int): Int = states.getValue(pkg)

        fun setComponentEnabledSettings(settings: List<*>, userId: Int, caller: String) {
            batchCalls++
            states["applied"] = PackageManager.COMPONENT_ENABLED_STATE_ENABLED
            if (throwAfterDelivery) throw IllegalStateException("Test service disconnected after partial delivery")
        }

        fun setApplicationEnabledSetting(pkg: String, target: Int, flags: Int, userId: Int, caller: String) {
            singleCalls.add(pkg)
            if (pkg == "retry") states[pkg] = target
        }
    }

    @Test fun retriesOnlyUnappliedPackagesAfterAcknowledgedOrInterruptedBatch() {
        assumeTrue(Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU)
        for (interrupted in listOf(false, true)) {
            val service = PartialPackageManager(interrupted)
            val failures = mutableListOf<String>()
            val verified = HShizuku.Packages(service).setDisabled(service.states.keys.toList(), false, emptySet(), null) { pkg, _ ->
                failures.add(pkg)
            }
            assertEquals(1, service.batchCalls)
            assertEquals(listOf("retry", "refused"), service.singleCalls)
            assertEquals(setOf("applied", "retry"), verified)
            assertEquals(listOf("refused"), failures)
        }
    }

    @Test fun deniedSystemAppChangePreservesEnabledState() = runBlocking {
        val pkg = fixture().packageName
        val oldSetting = pm.getApplicationEnabledSetting(pkg)
        val oldMode = prefs.getString(HailData.WORKING_MODE, null)
        try {
            prefs.edit().putString(HailData.WORKING_MODE, HailData.MODE_PRIVAPP_DISABLE).commit()
            ctx.startActivity(requireNotNull(pm.getLaunchIntentForPackage(pkg)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            assertTrue(device.wait(Until.hasObject(By.pkg(pkg)), 10_000))
            fun stopped() = pm.getApplicationInfo(pkg, 0).flags and ApplicationInfo.FLAG_STOPPED != 0
            assertFalse(stopped())
            instrumentation.uiAutomation.adoptShellPermissionIdentity("android.permission.FORCE_STOP_PACKAGES")
            val denied = try {
                AppManager.changeFrozen(listOf(pkg), true)
            } finally {
                instrumentation.uiAutomation.dropShellPermissionIdentity()
            }
            assertFalse("A denied disable must leave a running app alone", stopped())
            assertEquals(setOf(pkg), denied.failed)
            assertTrue(denied.changed.isEmpty())
            val message = AppManager.resultMessage(denied, true)
            assertTrue(message.startsWith(ctx.getString(R.string.system_app_change_failed, pkg)))
            assertTrue("Expected the platform refusal", message.lineSequence().drop(1).any { it.contains(pkg) })
            assertEquals(oldSetting, pm.getApplicationEnabledSetting(pkg))
        } finally {
            device.pressHome()
            prefs.edit().putString(HailData.WORKING_MODE, oldMode).commit()
        }
        Unit
    }

    @Test fun retainedSystemAppShowsProfileStatusAndCanBeRecheckedFromHome() {
        val info = fixture()
        assumeTrue(Build.HARDWARE in setOf("ranchu", "goldfish"))
        val pkg = info.packageName
        val user = HPackages.myUserId
        val label = info.loadLabel(pm).toString()
        val saved = HailData.checkedList.toList()
        val installed = "package:$pkg"
        fun listed() = shell("pm list packages --user $user $pkg").lineSequence().any { it == installed }
        assertTrue(listed())
        try {
            assertTrue(shell("pm uninstall -k --user $user $pkg").contains("Success"))
            assertFalse(listed())
            assertTrue(shell("pm list packages -u --user $user $pkg").lineSequence().any { it == installed })
            assertEquals(false, HPackages.findForUser(pkg)?.installed)
            assertEquals(false, HPackages.packagesForUser()[pkg]?.installed)
            assertEquals(setOf(pkg), runBlocking {
                AppManager.changeFrozen(listOf(pkg), true, mode = HailData.MODE_DEFAULT)
            }.notInstalled)
            assertFalse(listed())
            instrumentation.runOnMainSync { HailData.checkedList.clear(); HailData.checkedList.add(AppInfo(pkg)) }
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                await(By.res(ctx.packageName, "nav_home")).click()
                val row = By.res(ctx.packageName, "app_name").text(label)
                await(row).click()
                await(By.res(ctx.packageName, "action_feedback_message").text(ctx.getString(R.string.unavailable_app_inline)))
                assertFalse("A retained app tap should stay on the page", device.hasObject(By.res(ctx.packageName, "report")))
                assertFalse("Retained rows no longer show an inactive caption", device.hasObject(By.res(ctx.packageName, "app_availability")))
                await(row).longClick()
                fun report(id: Int) = By.res(ctx.packageName, "report").textContains(ctx.getString(id))
                await(report(R.string.package_retained_here))
                assertFalse(listed())
                device.pressBack()
                assertTrue(shell("cmd package install-existing --user $user $pkg").contains(pkg))
                waitFor("Android restored fixture") { listed() }
                scenario.recreate()
                await(By.res(ctx.packageName, "nav_home")).click()
                await(row).longClick()
                await(text(R.string.package_status_controls)).click()
                await(report(R.string.package_enabled))
                device.pressBack()
                await(row)
                assertFalse(device.hasObject(By.res(ctx.packageName, "app_availability")))
            }
            Log.i("HailSystemApp", "Verified retained $pkg, no mutation while absent, restored current-user Home controls")
        } finally {
            if (!listed()) shell("cmd package install-existing --user $user $pkg")
            instrumentation.runOnMainSync { HailData.checkedList.clear(); HailData.checkedList.addAll(saved) }
            device.pressHome()
        }
    }

    @Test fun retainedSystemAppCanStoreShizukuOverrideWithoutReinstalling() = withAppFilters(true) { info ->
        assumeTrue(Build.HARDWARE in setOf("ranchu", "goldfish"))
        val pkg = info.packageName
        val user = HPackages.myUserId
        val oldSetting = pm.getApplicationEnabledSetting(pkg)
        val saved = HailData.checkedList.toList()
        val unknown = (1..7).map { "com.aistra.hail.testfixture.neverinstalled$it" }
        fun listed(name: String = pkg, retained: Boolean = false) = shell(
            "pm list packages ${if (retained) "-u " else ""}--user $user $name"
        ).lineSequence().any { it == "package:$name" }
        try {
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                selectShizukuDisable()
                val service = HShizuku.Packages()
                assertTrue(listed())
                assertTrue(unknown.none { listed(it, retained = true) })
                assertTrue(shell("pm uninstall -k --user $user $pkg").contains("Success"))
                assertFalse(listed())
                assertTrue(listed(retained = true))
                assertFalse(service.applications().any { it.packageName == pkg })
                assertTrue(service.applications(includeRetained = true).any { it.packageName == pkg })
                val lookup = PackageLookup(HailData.MODE_SHIZUKU_DISABLE)
                assertEquals(false, lookup.all(includeRetainedSystem = true)[pkg]?.installed)

                // DEFAULT can look enabled in metadata, but an explicit Enable must store setting 1.
                shell("pm default-state --user $user $pkg")
                assertEquals(PackageManager.COMPONENT_ENABLED_STATE_DEFAULT, service.setting(pkg))

                // Auto-freeze must not write a retained setting for an absent app, in
                // either the direct or batch inventory path. Manual controls below still can.
                for (selection in listOf(listOf(pkg), listOf(pkg) + unknown)) {
                    val automatic = runBlocking {
                        AppManager.changeFrozen(selection, true, mode = HailData.MODE_SHIZUKU_DISABLE,
                            source = "auto_freeze", installedOnly = true)
                    }
                    assertEquals(setOf(pkg), automatic.notInstalled)
                    assertTrue(automatic.changed.isEmpty())
                    assertTrue(automatic.failed.isEmpty())
                    assertTrue(automatic.retainedSettings.isEmpty())
                    assertEquals(PackageManager.COMPONENT_ENABLED_STATE_DEFAULT, service.setting(pkg))
                    assertFalse(listed())
                }
                val explicitEnable = runBlocking {
                    AppManager.changeFrozen(listOf(pkg), false, mode = HailData.MODE_SHIZUKU_DISABLE)
                }
                assertEquals(setOf(pkg), explicitEnable.changed)
                assertEquals(setOf(pkg), explicitEnable.retainedSettings)
                assertTrue(explicitEnable.failed.isEmpty())
                assertEquals(PackageManager.COMPONENT_ENABLED_STATE_ENABLED, service.setting(pkg))
                assertFalse("An explicit enabled override must not reinstall the app", listed())
                shell("pm default-state --user $user $pkg")
                assertEquals(PackageManager.COMPONENT_ENABLED_STATE_DEFAULT, service.setting(pkg))

                val mixedMessage = AppManager.resultMessage(FreezeResult(
                    changed = setOf(pkg), unchanged = setOf("com.aistra.hail.testfixture.one"),
                    missing = emptySet(), failed = emptySet(), singleLabel = "Retained fixture",
                    retainedSettings = setOf(pkg)
                ), true)
                assertEquals(ctx.getString(R.string.already_frozen, "1"), mixedMessage.lineSequence().first())
                assertFalse(mixedMessage.lineSequence().first().contains("Retained fixture"))

                // A status read is passive; an explicit control must reach the same setter as upstream.
                val beforeInspection = service.setting(pkg)
                scenario.onActivity { HailData.checkedList.clear(); HailData.checkedList.add(AppInfo(pkg)) }
                await(By.res(ctx.packageName, "nav_home")).click()
                await(By.res(ctx.packageName, "app_name").text(info.loadLabel(pm).toString())).longClick()
                await(By.res(ctx.packageName, "report").textContains(ctx.getString(R.string.package_retained_here)))
                assertEquals(beforeInspection, service.setting(pkg))
                assertFalse(listed())
                await(text(R.string.disable_app)).click()
                waitFor("Stored a user-disabled override for the retained system app") {
                    service.setting(pkg) == PackageManager.COMPONENT_ENABLED_STATE_DISABLED_USER
                }
                assertFalse("Disabling a retained package must not reinstall it", listed())
                await(text(R.string.enable_app)).click()
                waitFor("Restored the retained app's enabled override") {
                    service.setting(pkg) == PackageManager.COMPONENT_ENABLED_STATE_ENABLED
                }
                assertFalse("Enabling an override must not reinstall the retained package", listed())
                device.pressBack()

                await(By.res(ctx.packageName, "nav_apps")).click()
                await(searchForApp(scenario, pkg)).longClick()
                await(text(R.string.package_status_controls)).click()
                await(By.res(ctx.packageName, "report").textContains(ctx.getString(R.string.package_retained_here)))
                await(text(R.string.disable_app)).click()
                waitFor("Apps tab stored the disabled override") {
                    service.setting(pkg) == PackageManager.COMPONENT_ENABLED_STATE_DISABLED_USER
                }
                val unconfirmed = lookup.verifyRetainedEnabled(setOf(pkg, unknown.first()))
                assertEquals(setOf(pkg, unknown.first()), unconfirmed.unconfirmed)
                assertTrue(unconfirmed.retained.isEmpty())
                assertFalse(listed())
                await(text(R.string.enable_app)).click()
                waitFor("Apps tab restored the enabled override") {
                    service.setting(pkg) == PackageManager.COMPONENT_ENABLED_STATE_ENABLED
                }
                assertEquals(setOf(pkg), lookup.verifyRetainedEnabled(setOf(pkg)).retained)
                assertFalse(listed())
                device.pressBack()

                runBlocking {
                    // Explicit per-app controls may store a retained override in either direction.
                    for (disable in listOf(true, false)) {
                        val result = AppManager.changeFrozen(listOf(pkg), disable, mode = HailData.MODE_SHIZUKU_DISABLE)
                        assertEquals(AppManager.resultMessage(result, disable), setOf(pkg), result.changed)
                        assertTrue(result.missing.isEmpty())
                        assertTrue(result.notInstalled.isEmpty())
                        assertTrue(result.failed.isEmpty())
                        assertEquals(setOf(pkg), result.retainedSettings)
                        val expectedSetting = if (disable) PackageManager.COMPONENT_ENABLED_STATE_DISABLED_USER
                            else PackageManager.COMPONENT_ENABLED_STATE_ENABLED
                        assertEquals(expectedSetting, service.setting(pkg))
                        assertFalse("An override change must preserve installed=false", listed())
                        val repeated = AppManager.changeFrozen(listOf(pkg), disable, mode = HailData.MODE_SHIZUKU_DISABLE)
                        assertEquals(setOf(pkg), repeated.unchanged)
                        assertTrue(repeated.changed.isEmpty())
                        assertTrue(repeated.failed.isEmpty())
                        assertEquals(setOf(pkg), repeated.retainedSettings)

                        // The same retained record in an ordinary large selection is inactive,
                        // not a request to edit its stored override. Try the opposite operation
                        // so an accidental write would visibly change the verified setting.
                        val bulk = AppManager.changeFrozen(listOf(pkg) + unknown, !disable,
                            mode = HailData.MODE_SHIZUKU_DISABLE)
                        assertEquals(setOf(pkg), bulk.notInstalled)
                        assertEquals(unknown.toSet(), bulk.missing)
                        assertTrue(bulk.changed.isEmpty())
                        assertTrue(bulk.unchanged.isEmpty())
                        assertTrue(bulk.failed.isEmpty())
                        assertTrue(bulk.retainedSettings.isEmpty())
                        assertEquals("Bulk actions must not edit a retained override", expectedSetting, service.setting(pkg))
                        assertFalse("Bulk actions must not reinstall the retained package", listed())
                    }
                    val absent = AppManager.changeFrozen(listOf(unknown.first()), true, mode = HailData.MODE_SHIZUKU_DISABLE)
                    assertEquals(setOf(unknown.first()), absent.missing)
                    assertTrue(absent.changed.isEmpty())
                }
                assertTrue(unknown.none { listed(it, retained = true) })
                Log.i("HailSystemApp", "Verified retained $pkg: Shizuku stores and restores the override without reinstalling; unknown IDs remain absent")
            }
        } finally {
            if (!listed()) shell("cmd package install-existing --user $user $pkg")
            val reset = if (oldSetting == PackageManager.COMPONENT_ENABLED_STATE_DEFAULT) "default-state" else "enable"
            shell("pm $reset --user $user $pkg")
            instrumentation.runOnMainSync { HailData.checkedList.clear(); HailData.checkedList.addAll(saved) }
            device.pressHome()
        }
    }

    @Test fun installedDisableVerificationDoesNotRequireRedundantInstalledFlag() {
        // These records come from an installed-only query. Some OEM metadata omits FLAG_INSTALLED.
        val lookup = PackageLookup(HailData.MODE_SHIZUKU_DISABLE)
        val info = ApplicationInfo().apply {
            enabled = false
            flags = ApplicationInfo.FLAG_SYSTEM or ApplicationInfo.FLAG_STOPPED
        }
        assertEquals(DisableObservation.STOPPED, lookup.disableObservation(info))
        info.flags = ApplicationInfo.FLAG_SYSTEM
        assertEquals(DisableObservation.DISABLED, lookup.disableObservation(info))
        info.enabled = true
        assertEquals(DisableObservation.UNKNOWN, lookup.disableObservation(info))
        assertEquals(DisableObservation.UNKNOWN, lookup.disableObservation(null))
    }

    @Test fun installedEvidenceAndRecycledHomeColorsAreIndependentOfRetainedFlags() {
        val info = fixture()
        val missingFlag = ApplicationInfo(info).apply { flags = flags and ApplicationInfo.FLAG_INSTALLED.inv() }
        val verified = HPackages.UserPackage(missingFlag, true)
        assertEquals(AppInfo.State.UNFROZEN, AppManager.state(verified, HailData.MODE_SHIZUKU_DISABLE))
        assertEquals(AppInfo.State.NOT_INSTALLED, AppManager.state(verified.copy(installed = false), HailData.MODE_SHIZUKU_DISABLE))
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            scenario.onActivity { host ->
                val adapter = PagerAdapter()
                val holder = adapter.onCreateViewHolder(FrameLayout(host), 0)
                val colors = holder.binding.appName.textColors
                val absent = HomeRow(AppInfo("test.absent"), null, "Absent", AppInfo.State.NOT_FOUND,
                    false, false, false, true, 14f)
                val active = absent.copy(info = AppInfo(info.packageName), application = info, state = AppInfo.State.UNFROZEN)
                adapter.submitList(listOf(absent, active))
                adapter.onBindViewHolder(holder, 0)
                assertEquals(android.view.View.VISIBLE, holder.binding.appAvailability.visibility)
                adapter.onBindViewHolder(holder, 1)
                assertEquals(android.view.View.GONE, holder.binding.appAvailability.visibility)
                assertSame(colors, holder.binding.appName.textColors)
                adapter.onViewRecycled(holder)
            }
        }
    }
}
