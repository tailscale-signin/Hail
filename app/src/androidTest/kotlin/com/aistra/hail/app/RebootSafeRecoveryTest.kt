package com.aistra.hail.app

import android.Manifest
import android.app.UiAutomation
import android.content.ComponentName
import android.content.Intent
import android.provider.Settings
import android.os.ParcelFileDescriptor
import androidx.preference.PreferenceManager
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.Configurator
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.Until
import com.aistra.hail.firewall.utils.FreezeFirewall
import com.aistra.hail.shortcut.ShortcutPinAccessibilityService
import com.aistra.hail.shortcut.ShortcutBatchController
import com.aistra.hail.shortcut.RebootRecoveryMatcher
import com.aistra.hail.ui.api.InternalActionActivity
import com.aistra.hail.utils.HPackages
import com.aistra.hail.utils.HShizuku
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import rikka.shizuku.Shizuku

/** The disposable emulator keeps Android's package state when its shell service dies.
 * Exercise the actual OS recovery dialog, not a mock success or an ADB unsuspend command. */
@RunWith(AndroidJUnit4::class)
class RebootSafeRecoveryTest {
    @Test fun nativeShortcutRecoversWhileShizukuIsStopped() = runBlocking {
        assumeTrue(InstrumentationRegistry.getArguments().getString("hailCiFixtures") == "true")
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val originalFlags = Configurator.getInstance().uiAutomationFlags
        Configurator.getInstance().setUiAutomationFlags(UiAutomation.FLAG_DONT_SUPPRESS_ACCESSIBILITY_SERVICES)
        val automation = requireNotNull(instrumentation.getUiAutomation(UiAutomation.FLAG_DONT_SUPPRESS_ACCESSIBILITY_SERVICES))
        val device = UiDevice.getInstance(instrumentation)
        val pkg = "com.aistra.hail.testfixture.recovery"
        val automaticPkg = "com.aistra.hail.testfixture.recoveryauto"
        val assistant = ComponentName(context, ShortcutPinAccessibilityService::class.java)
        val originalServices = Settings.Secure.getString(context.contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES)
        val originalEnabled = Settings.Secure.getString(context.contentResolver, Settings.Secure.ACCESSIBILITY_ENABLED)
        fun putSecure(key: String, value: String?) {
            automation.adoptShellPermissionIdentity(Manifest.permission.WRITE_SECURE_SETTINGS)
            try {
                assertTrue(Settings.Secure.putString(context.contentResolver, key, value))
                assertEquals(value, Settings.Secure.getString(context.contentResolver, key))
            } finally {
                automation.dropShellPermissionIdentity()
            }
        }
        val prefs = PreferenceManager.getDefaultSharedPreferences(context)
        val keys = setOf(HailData.WORKING_MODE, HailData.REBOOT_SAFE_FREEZING,
            HailData.AUTO_FREEZE_AFTER_LOCK, HailData.BIOMETRIC_LOGIN)
        val before = prefs.all.filterKeys { it in keys }
        fun shell(command: String): String = ParcelFileDescriptor.AutoCloseInputStream(
            automation.executeShellCommand(command)).bufferedReader().use { it.readText().trim() }
        suspend fun awaitState(stage: String, predicate: () -> Boolean) {
            try {
                withTimeout(15_000L) { while (!predicate()) delay(100L) }
            } catch (error: kotlinx.coroutines.TimeoutCancellationException) {
                throw AssertionError("Recovery fixture timed out at $stage; assistantConnected=${ShortcutPinAccessibilityService.isConnected()}; " +
                    "assistantEnabled=${ShortcutPinAccessibilityService.isEnabled(context)}; shizuku=${Shizuku.pingBinder()}; " +
                    "manualSuspended=${context.packageManager.isPackageSuspended(pkg)}; autoSuspended=${context.packageManager.isPackageSuspended(automaticPkg)}", error)
            }
        }
        fun launchShortcut(packageName: String = pkg) {
            context.startActivity(HailApi.getIntentForPackage(HailApi.ACTION_LAUNCH, packageName)
                .putExtra(HailApi.EXTRA_ORIGIN, HailApi.SHORTCUT)
                .setClass(context, InternalActionActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }
        // The fixture opt-in and emulator identity are both required before any mutation or cleanup.
        if (shell("getprop ro.kernel.qemu") != "1" && shell("getprop ro.boot.qemu") != "1") {
            Configurator.getInstance().setUiAutomationFlags(originalFlags)
            instrumentation.getUiAutomation(originalFlags)
            throw AssertionError("Secure settings fixture must run only on an emulator")
        }
        val wifiBefore = shell("settings get global wifi_on")
        val dataBefore = shell("settings get global mobile_data")
        var radiosChanged = false
        try {
            assertNotNull(context.packageManager.getLaunchIntentForPackage(pkg))
            assertNotNull(context.packageManager.getLaunchIntentForPackage(automaticPkg))
            assertFalse(HailData.isChecked(pkg))
            assertFalse(HailData.isChecked(automaticPkg))
            ShortcutBatchController.initialize(context)
            ShortcutBatchController.cancel()
            device.wakeUp()
            shell("wm dismiss-keyguard")
            awaitState("initial Shizuku authorization") { HShizuku.isAuthorized() }
            assertEquals("CI must use non-root Shizuku for this test", 2000, Shizuku.getUid())
            assertTrue(prefs.edit().putString(HailData.WORKING_MODE, HailData.MODE_SHIZUKU_DISABLE)
                .putBoolean(HailData.REBOOT_SAFE_FREEZING, true)
                .putBoolean(HailData.AUTO_FREEZE_AFTER_LOCK, false)
                .putBoolean(HailData.BIOMETRIC_LOGIN, false).commit())
            withContext(Dispatchers.Main) {
                HailData.addCheckedApp(pkg)
                HailData.addCheckedApp(automaticPkg)
            }
            val result = AppManager.changeFrozen(listOf(pkg, automaticPkg), true)
            assertEquals(result.failureReasons.toString(), setOf(pkg, automaticPkg), result.changed)
            assertTrue(automaticPkg in RebootSafeFreeze.tracked())
            assertTrue(context.packageManager.isPackageSuspended(automaticPkg))
            assertTrue("Suspension must be recorded before the backend is lost", pkg in RebootSafeFreeze.tracked())
            assertTrue(context.packageManager.isPackageSuspended(pkg))
            assertTrue("Reboot-safe freeze must not hard-disable the target",
                requireNotNull(HPackages.getApplicationInfoOrNull(pkg)).enabled)

            // Turning the toggle off must not strand an already suspended app.
            assertTrue(prefs.edit().putBoolean(HailData.REBOOT_SAFE_FREEZING, false).commit())
            assertTrue(AppManager.isAppFrozen(requireNotNull(HPackages.getApplicationInfoOrNull(pkg))))
            if (android.os.Build.VERSION.SDK_INT >= 33 && FreezeFirewall.automaticEnabled(context)) {
                assertTrue("Reboot-safe Disable must retain automatic firewall ownership or pending intent",
                    pkg in FreezeFirewall.tracked(context))
                AppManager.reconcileFreezeFirewall(setOf(pkg))
                assertTrue("Reconciliation must not release a still-suspended app's rule",
                    pkg in FreezeFirewall.tracked(context))
            }
            val pid = shell("pidof shizuku_server")
            assertTrue("Expected exactly one disposable CI server PID: $pid", pid.matches(Regex("[0-9]+")))
            shell("kill -9 $pid")
            awaitState("Shizuku binder death") { !Shizuku.pingBinder() && !HShizuku.isAuthorized() }
            assertTrue("Android suspension must survive backend death", context.packageManager.isPackageSuspended(pkg))

            // Cancel once: the system must not report thaw merely for displaying the dialog.
            launchShortcut()
            assertNotNull("System must offer its native recovery action",
                device.wait(Until.findObject(By.res("android", "button3")), 15_000))
            device.pressBack()
            assertTrue("Cancelling recovery must leave Android's suspension intact", context.packageManager.isPackageSuspended(pkg))

            launchShortcut()
            val recover = requireNotNull(device.wait(Until.findObject(By.res("android", "button3")), 15_000)) {
                "Native recovery button missing with Shizuku stopped"
            }
            recover.click()
            awaitState("manual native unsuspend") { !context.packageManager.isPackageSuspended(pkg) }
            assertTrue("The original shortcut must launch the recovered app",
                device.wait(Until.hasObject(By.pkg(pkg)), 15_000))
            assertFalse("Recovery must not have restarted Shizuku", Shizuku.pingBinder())
            // The independent firewall journal keeps any cleanup debt until its backend is
            // available. A native unsuspend must not re-acquire a frozen-app deny.
            AppManager.reconcileFreezeFirewall(setOf(pkg))

            // Enable the existing assistant only on this disposable emulator. This is not a
            // production permission grant. No test UI click or shell unsuspend follows the tap.
            device.pressHome()
            val services = originalServices.orEmpty().split(':').filter {
                it.isNotBlank() && ComponentName.unflattenFromString(it) != assistant
            } + assistant.flattenToString()
            putSecure(Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES, services.joinToString(":"))
            putSecure(Settings.Secure.ACCESSIBILITY_ENABLED, "1")
            awaitState("assistant enable and connection") { ShortcutPinAccessibilityService.isEnabled(context) && ShortcutPinAccessibilityService.isConnected() }
            assertTrue(prefs.edit().putBoolean(HailData.REBOOT_SAFE_FREEZING, true).commit())
            assertNotNull("The real native dialog must have an unambiguous localized match",
                RebootRecoveryMatcher.prepare(automaticPkg, HailData.workingMode))
            assertTrue("The target must still be suspended immediately before the single tap",
                context.packageManager.isPackageSuspended(automaticPkg))
            radiosChanged = true
            shell("svc wifi disable")
            shell("svc data disable")
            awaitState("Wi-Fi disabled") { shell("settings get global wifi_on") == "0" }
            launchShortcut(automaticPkg)
            awaitState("automatic native unsuspend") { !context.packageManager.isPackageSuspended(automaticPkg) }
            assertTrue("Single shortcut tap must open the actual app without a confirmation click",
                device.wait(Until.hasObject(By.pkg(automaticPkg)), 15_000))
            assertFalse("Automatic recovery must not start Shizuku", Shizuku.pingBinder())
        } finally {
            // Shell cleanup is strictly a test-fixture teardown, never a production recovery path.
            shell("pm unsuspend $pkg")
            shell("pm unsuspend $automaticPkg")
            RebootSafeFreeze.forget(setOf(pkg, automaticPkg))
            withContext(Dispatchers.Main) {
                HailData.removeCheckedApp(pkg)
                HailData.removeCheckedApp(automaticPkg)
            }
            prefs.edit().apply {
                keys.forEach { key ->
                    when (val value = before[key]) {
                        is String -> putString(key, value)
                        is Boolean -> putBoolean(key, value)
                        else -> remove(key)
                    }
                }
            }.commit()
            try {
                if (radiosChanged) {
                    if (wifiBefore == "1") shell("svc wifi enable")
                    if (dataBefore == "1") shell("svc data enable")
                }
                putSecure(Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES, originalServices)
                putSecure(Settings.Secure.ACCESSIBILITY_ENABLED, originalEnabled)
                device.pressHome()
            } finally {
                Configurator.getInstance().setUiAutomationFlags(originalFlags)
                instrumentation.getUiAutomation(originalFlags)
            }
        }
        Unit
    }
}
