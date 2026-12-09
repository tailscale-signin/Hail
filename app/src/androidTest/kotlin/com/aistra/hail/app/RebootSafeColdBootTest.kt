package com.aistra.hail.app

import android.Manifest
import android.app.UiAutomation
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.ParcelFileDescriptor
import android.provider.Settings
import androidx.preference.PreferenceManager
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.Configurator
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.Until
import com.aistra.hail.shortcut.ShortcutBatchController
import com.aistra.hail.shortcut.ShortcutPinAccessibilityService
import com.aistra.hail.ui.api.InternalActionActivity
import com.aistra.hail.utils.HPackages
import com.aistra.hail.utils.HShizuku
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import rikka.shizuku.Shizuku

/** Two separately invoked phases around an actual emulator reboot. No test UI
 * confirmation or package enable/unsuspend command is used during recovery. */
@RunWith(AndroidJUnit4::class)
class RebootSafeColdBootTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val prefs = PreferenceManager.getDefaultSharedPreferences(context)
    private val backup = context.getSharedPreferences("ci_reboot_safe_cold_boot", Context.MODE_PRIVATE)
    private val suspendedPkg = "com.aistra.hail.testfixture.recoveryboot"
    private val stoppedPkg = "com.aistra.hail.testfixture.recoverystop"
    private val keys = listOf(HailData.WORKING_MODE, HailData.REBOOT_SAFE_FREEZING,
        HailData.AUTO_FREEZE_AFTER_LOCK, HailData.BIOMETRIC_LOGIN)
    private val assistant = ComponentName(context, ShortcutPinAccessibilityService::class.java)

    private fun automation() = requireNotNull(instrumentation.getUiAutomation(
        UiAutomation.FLAG_DONT_SUPPRESS_ACCESSIBILITY_SERVICES))

    private fun shell(command: String): String = ParcelFileDescriptor.AutoCloseInputStream(
        automation().executeShellCommand(command)).bufferedReader().use { it.readText().trim() }

    private fun fixtureOnly(): Int {
        assumeTrue(InstrumentationRegistry.getArguments().getString("hailCiFixtures") == "true")
        val flags = Configurator.getInstance().uiAutomationFlags
        Configurator.getInstance().setUiAutomationFlags(UiAutomation.FLAG_DONT_SUPPRESS_ACCESSIBILITY_SERVICES)
        try {
            assertTrue("Only the disposable emulator may use this fixture",
                shell("getprop ro.kernel.qemu") == "1" || shell("getprop ro.boot.qemu") == "1")
            return flags
        } catch (error: Throwable) {
            restoreFlags(flags)
            throw error
        }
    }

    private fun restoreFlags(flags: Int) {
        Configurator.getInstance().setUiAutomationFlags(flags)
        instrumentation.getUiAutomation(flags)
    }

    private fun secure(key: String, value: String?) {
        val ui = automation()
        ui.adoptShellPermissionIdentity(Manifest.permission.WRITE_SECURE_SETTINGS)
        try {
            assertTrue(Settings.Secure.putString(context.contentResolver, key, value))
            assertEquals(value, Settings.Secure.getString(context.contentResolver, key))
        } finally {
            ui.dropShellPermissionIdentity()
        }
    }

    private suspend fun awaitState(predicate: () -> Boolean) {
        withTimeout(20_000L) { while (!predicate()) delay(100) }
    }

    private fun launchShortcut(pkg: String) {
        context.startActivity(HailApi.getIntentForPackage(HailApi.ACTION_LAUNCH, pkg)
            .putExtra(HailApi.EXTRA_ORIGIN, HailApi.SHORTCUT)
            .setClass(context, InternalActionActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }

    @Test fun prepareFrozenPackages() = runBlocking {
        val originalFlags = fixtureOnly()
        try {
            assertTrue(android.os.Build.VERSION.SDK_INT >= 35)
            awaitState { HShizuku.isAuthorized() }
            assertEquals(2000, Shizuku.getUid())
            assertFalse(HailData.isChecked(suspendedPkg))
            assertFalse(HailData.isChecked(stoppedPkg))
            assertFalse(backup.contains("bootId"))
            val original = backup.edit().clear().putString("bootId", shell("cat /proc/sys/kernel/random/boot_id"))
                .putString("services", Settings.Secure.getString(context.contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES))
                .putString("enabled", Settings.Secure.getString(context.contentResolver, Settings.Secure.ACCESSIBILITY_ENABLED))
            for (key in keys) when (val value = prefs.all[key]) {
                is String -> original.putString(key, value)
                is Boolean -> original.putBoolean(key, value)
            }
            assertTrue(original.commit())
            ShortcutBatchController.initialize(context)
            ShortcutBatchController.cancel()
            val services = backup.getString("services", null).orEmpty().split(':').filter {
                it.isNotBlank() && ComponentName.unflattenFromString(it) != assistant
            } + assistant.flattenToString()
            secure(Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES, services.joinToString(":"))
            secure(Settings.Secure.ACCESSIBILITY_ENABLED, "1")
            awaitState { ShortcutPinAccessibilityService.isEnabled(context) && ShortcutPinAccessibilityService.isConnected() }
            assertTrue(prefs.edit().putString(HailData.WORKING_MODE, HailData.MODE_SHIZUKU_DISABLE)
                .putBoolean(HailData.REBOOT_SAFE_FREEZING, true)
                .putBoolean(HailData.AUTO_FREEZE_AFTER_LOCK, false)
                .putBoolean(HailData.BIOMETRIC_LOGIN, false).commit())
            withContext(Dispatchers.Main) {
                HailData.addCheckedApp(suspendedPkg)
                HailData.addCheckedApp(stoppedPkg)
            }
            // Legacy disabled apps are not silently re-enabled by changing the toggle.
            assertTrue(prefs.edit().putBoolean(HailData.REBOOT_SAFE_FREEZING, false).commit())
            val legacy = AppManager.changeFrozen(listOf(suspendedPkg), true)
            assertEquals(legacy.failureReasons.toString(), setOf(suspendedPkg), legacy.changed)
            assertFalse(requireNotNull(HPackages.getApplicationInfoOrNull(suspendedPkg)).enabled)
            assertTrue(prefs.edit().putBoolean(HailData.REBOOT_SAFE_FREEZING, true).commit())
            assertFalse("Opting in must not silently enable a legacy freeze",
                requireNotNull(HPackages.getApplicationInfoOrNull(suspendedPkg)).enabled)
            // An explicit shortcut tap authorizes the normal online unfreeze; its next freeze
            // can then use suspension without weakening other apps or administrator policies.
            val device = UiDevice.getInstance(instrumentation)
            device.wakeUp()
            shell("wm dismiss-keyguard")
            launchShortcut(suspendedPkg)
            awaitState { HPackages.getApplicationInfoOrNull(suspendedPkg)?.enabled == true }
            assertTrue(device.wait(Until.hasObject(By.pkg(suspendedPkg)), 15_000))
            device.pressHome()
            val suspended = AppManager.changeFrozen(listOf(suspendedPkg), true)
            assertEquals(suspended.failureReasons.toString(), setOf(suspendedPkg), suspended.changed)
            assertTrue(context.packageManager.isPackageSuspended(suspendedPkg))
            assertTrue(suspendedPkg in RebootSafeFreeze.tracked())
            // Launch first: a freshly installed fixture already has FLAG_STOPPED, so merely
            // accepting an unchanged result would not test an actual force-stop operation.
            launchShortcut(stoppedPkg)
            awaitState { !HPackages.isAppStopped(stoppedPkg) }
            assertTrue(device.wait(Until.hasObject(By.pkg(stoppedPkg)), 15_000))
            device.pressHome()
            val stopped = AppManager.changeFrozen(listOf(stoppedPkg), true, mode = HailData.MODE_SHIZUKU_STOP)
            assertEquals(stopped.failureReasons.toString(), setOf(stoppedPkg), stopped.changed)
            assertTrue(HPackages.isAppStopped(stoppedPkg))
            assertFalse(context.packageManager.isPackageSuspended(stoppedPkg))
            assertTrue("Assistant grant must still exist before reboot",
                ShortcutPinAccessibilityService.isAuthorizedInSettings(context))
        } finally {
            restoreFlags(originalFlags)
        }
        Unit
    }

    @Test fun recoverAfterReboot() = runBlocking {
        val originalFlags = fixtureOnly()
        val device = UiDevice.getInstance(instrumentation)
        try {
            val bootPid = requireNotNull(InstrumentationRegistry.getArguments().getString("hailColdBootPid")).toInt()
            assertEquals("Instrumentation must attach to the original boot-bound Hail process",
                bootPid, android.os.Process.myPid())
            assertTrue(backup.contains("bootId"))
            assertNotEquals(backup.getString("bootId", null), shell("cat /proc/sys/kernel/random/boot_id"))
            assertEquals("0", shell("settings get global wifi_on"))
            assertTrue("Mobile data must be off or unavailable", shell("settings get global mobile_data") in setOf("0", "null"))
            assertTrue("Reboot must leave Shizuku unavailable", !Shizuku.pingBinder() && !HShizuku.isAuthorized())
            assertTrue(HailData.rebootSafeFreezing)
            assertTrue(HailData.isChecked(suspendedPkg))
            assertTrue(suspendedPkg in RebootSafeFreeze.tracked())
            assertTrue("Suspension must persist across the actual reboot", context.packageManager.isPackageSuspended(suspendedPkg))
            assertTrue("Force-stop must persist across the actual reboot", HPackages.isAppStopped(stoppedPkg))
            // Check the persisted grant separately from Android's asynchronously bound service
            // list; neither this test nor Hail may grant or re-enable it after reboot.
            val persistedServices = Settings.Secure.getString(context.contentResolver,
                Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES)
            val persistedEnabled = Settings.Secure.getInt(context.contentResolver,
                Settings.Secure.ACCESSIBILITY_ENABLED, 0)
            assertEquals("The accessibility grant must persist across reboot", 1, persistedEnabled)
            assertTrue("Previously authorized assistant must remain in secure settings: $persistedServices",
                persistedServices.orEmpty().split(':').any { ComponentName.unflattenFromString(it) == assistant })
            assertTrue(ShortcutPinAccessibilityService.isAuthorizedInSettings(context))
            device.wakeUp()
            shell("wm dismiss-keyguard")
            device.pressHome()
            // Boot completed does not imply accessibility binding completed. Do not click or
            // mutate settings here; require the original authorized service to actually connect.
            val bound = withTimeoutOrNull(20_000L) {
                while (!ShortcutPinAccessibilityService.isEnabled(context) ||
                    !ShortcutPinAccessibilityService.isConnected()) delay(100)
                true
            } == true
            assertTrue("Previously authorized assistant must bind after reboot; " +
                "enabled=${ShortcutPinAccessibilityService.isEnabled(context)}, " +
                "connected=${ShortcutPinAccessibilityService.isConnected()}, " +
                "accessibility=${shell("dumpsys accessibility").take(4000)}", bound)
            assertFalse("Waiting for Android must not restart Shizuku", Shizuku.pingBinder())

            launchShortcut(suspendedPkg)
            awaitState { !context.packageManager.isPackageSuspended(suspendedPkg) }
            assertTrue("The suspended target must actually open", device.wait(Until.hasObject(By.pkg(suspendedPkg)), 15_000))
            assertFalse(Shizuku.pingBinder())

            assertTrue(prefs.edit().putString(HailData.WORKING_MODE, HailData.MODE_SHIZUKU_STOP).commit())
            device.pressHome()
            launchShortcut(stoppedPkg)
            awaitState { !HPackages.isAppStopped(stoppedPkg) }
            assertTrue("The force-stopped target must actually open", device.wait(Until.hasObject(By.pkg(stoppedPkg)), 15_000))
            assertFalse(Shizuku.pingBinder())
        } finally {
            try {
                // Fixture teardown only, after recovery assertions.
                shell("pm unsuspend $suspendedPkg")
                RebootSafeFreeze.forget(setOf(suspendedPkg))
                withContext(Dispatchers.Main) {
                    HailData.removeCheckedApp(suspendedPkg)
                    HailData.removeCheckedApp(stoppedPkg)
                }
                val restored = prefs.edit()
                keys.forEach { key ->
                    when (val value = backup.all[key]) {
                        is String -> restored.putString(key, value)
                        is Boolean -> restored.putBoolean(key, value)
                        else -> restored.remove(key)
                    }
                }
                restored.commit()
                secure(Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES, backup.getString("services", null))
                secure(Settings.Secure.ACCESSIBILITY_ENABLED, backup.getString("enabled", null))
                backup.edit().clear().commit()
                device.pressHome()
            } finally {
                restoreFlags(originalFlags)
            }
        }
        Unit
    }
}
