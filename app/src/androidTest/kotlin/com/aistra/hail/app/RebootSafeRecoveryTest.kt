package com.aistra.hail.app

import android.content.Intent
import android.os.ParcelFileDescriptor
import androidx.preference.PreferenceManager
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.Until
import com.aistra.hail.firewall.utils.FreezeFirewall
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
        val device = UiDevice.getInstance(instrumentation)
        val pkg = "com.aistra.hail.testfixture.recovery"
        val prefs = PreferenceManager.getDefaultSharedPreferences(context)
        val keys = setOf(HailData.WORKING_MODE, HailData.REBOOT_SAFE_FREEZING,
            HailData.AUTO_FREEZE_AFTER_LOCK, HailData.BIOMETRIC_LOGIN)
        val before = prefs.all.filterKeys { it in keys }
        fun shell(command: String): String = ParcelFileDescriptor.AutoCloseInputStream(
            instrumentation.uiAutomation.executeShellCommand(command)).bufferedReader().use { it.readText().trim() }
        suspend fun awaitState(predicate: () -> Boolean) {
            withTimeout(15_000L) { while (!predicate()) delay(100L) }
        }
        fun launchShortcut() {
            context.startActivity(HailApi.getIntentForPackage(HailApi.ACTION_LAUNCH, pkg)
                .putExtra(HailApi.EXTRA_ORIGIN, HailApi.SHORTCUT)
                .setClass(context, InternalActionActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }
        assertNotNull(context.packageManager.getLaunchIntentForPackage(pkg))
        assertFalse(HailData.isChecked(pkg))
        try {
            awaitState { HShizuku.isAuthorized() }
            assertEquals("CI must use non-root Shizuku for this test", 2000, Shizuku.getUid())
            assertTrue(prefs.edit().putString(HailData.WORKING_MODE, HailData.MODE_SHIZUKU_DISABLE)
                .putBoolean(HailData.REBOOT_SAFE_FREEZING, true)
                .putBoolean(HailData.AUTO_FREEZE_AFTER_LOCK, false)
                .putBoolean(HailData.BIOMETRIC_LOGIN, false).commit())
            withContext(Dispatchers.Main) { HailData.addCheckedApp(pkg) }
            val result = AppManager.changeFrozen(listOf(pkg), true)
            assertEquals(result.failureReasons.toString(), setOf(pkg), result.changed)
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
            awaitState { !Shizuku.pingBinder() && !HShizuku.isAuthorized() }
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
            awaitState { !context.packageManager.isPackageSuspended(pkg) }
            assertTrue("The original shortcut must launch the recovered app",
                device.wait(Until.hasObject(By.pkg(pkg)), 15_000))
            assertFalse("Recovery must not have restarted Shizuku", Shizuku.pingBinder())
            // The independent firewall journal keeps any cleanup debt until its backend is
            // available. A native unsuspend must not re-acquire a frozen-app deny.
            AppManager.reconcileFreezeFirewall(setOf(pkg))
        } finally {
            // Shell cleanup is strictly a test-fixture teardown, never a production recovery path.
            shell("pm unsuspend $pkg")
            RebootSafeFreeze.forget(setOf(pkg))
            withContext(Dispatchers.Main) { HailData.removeCheckedApp(pkg) }
            prefs.edit().apply {
                keys.forEach { key ->
                    when (val value = before[key]) {
                        is String -> putString(key, value)
                        is Boolean -> putBoolean(key, value)
                        else -> remove(key)
                    }
                }
            }.commit()
            device.pressHome()
        }
        Unit
    }
}
