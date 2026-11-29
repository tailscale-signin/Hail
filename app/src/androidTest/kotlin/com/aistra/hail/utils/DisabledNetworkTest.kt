package com.aistra.hail.utils

import android.Manifest
import android.content.ComponentName
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import androidx.preference.PreferenceManager
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.Until
import com.aistra.hail.R
import com.aistra.hail.app.AppManager
import com.aistra.hail.app.HailData
import com.aistra.hail.ui.main.MainActivity
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import rikka.shizuku.Shizuku
import java.util.regex.Pattern

@RunWith(AndroidJUnit4::class)
class DisabledNetworkTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val pm = context.packageManager
    private val device = UiDevice.getInstance(instrumentation)
    private val preferences = PreferenceManager.getDefaultSharedPreferences(context)
    private val target = "com.aistra.hail.testfixture.network"
    private val control = "com.aistra.hail.testfixture.networkcontrol"

    @Test fun disabledPackageStopsServicesAndSocketTrafficUntilEnabledAgain() = runBlocking {
        assumeTrue(InstrumentationRegistry.getArguments().getString("hailCiFixtures") == "true")
        val originalMode = preferences.getString(HailData.WORKING_MODE, null)
        val originalSettings = listOf(target, control).associateWith(pm::getApplicationEnabledSetting)
        val originalInternet = listOf(target, control).associateWith {
            pm.checkPermission(Manifest.permission.INTERNET, it)
        }
        assertEquals("Firewall wireless ADB requires local socket access", PackageManager.PERMISSION_GRANTED,
            pm.checkPermission(Manifest.permission.INTERNET, context.packageName))
        originalInternet.values.forEach { assertEquals(PackageManager.PERMISSION_GRANTED, it) }
        try {
            preferences.edit().putString(HailData.WORKING_MODE, HailData.MODE_DEFAULT).commit()
            ActivityScenario.launch(MainActivity::class.java).use {
                selectShizukuDisable()
                val enable = AppManager.changeFrozen(listOf(target, control), false,
                    mode = HailData.MODE_SHIZUKU_DISABLE)
                assertTrue(AppManager.resultMessage(enable, false), enable.failed.isEmpty())
                launch(control)
                waitFor("Independent control service acknowledged real TCP packets") {
                    acknowledgements(control)?.let { count -> count >= 3 } == true && processesExist(control)
                }
                launch(target)
                waitFor("Target activity, worker process and TCP traffic are running") {
                    acknowledgements(target)?.let { count -> count >= 3 } == true && processesExist(target) &&
                        counter(target, "receiver-count.txt")?.let { count -> count >= 1 } == true
                }
                val beforeFreeze = requireNotNull(acknowledgements(target))
                waitFor("Target TCP acknowledgements advance while enabled") {
                    acknowledgements(target)?.let { it >= beforeFreeze + 3 } == true
                }
                val result = AppManager.changeFrozen(listOf(target), true, mode = HailData.MODE_SHIZUKU_DISABLE)
                assertEquals(AppManager.resultMessage(result, true), setOf(target), result.changed)
                assertTrue(result.failed.isEmpty())
                waitFor("The disabled package is stopped and both of its processes are gone") {
                    disabledAndStopped() && noProcesses(target)
                }
                val stoppedPackets = requireNotNull(acknowledgements(target))
                val stoppedReceivers = requireNotNull(counter(target, "receiver-count.txt"))
                val controlPackets = requireNotNull(acknowledgements(control))

                // Normal component queries must not resolve the disabled package, even though
                // its complete component metadata remains installed and can be read explicitly.
                assertNull(pm.resolveActivity(component(target, "ProbeActivity"), 0))
                assertNull(pm.resolveService(component(target, "ProbeService"), 0))
                assertTrue(pm.queryBroadcastReceivers(component(target, "ProbeReceiver"), 0).isEmpty())
                val start = runCatching { context.startService(component(target, "ProbeService")) }
                assertTrue("Starting a disabled service must be refused", start.isFailure || start.getOrNull() == null)
                context.sendBroadcast(component(target, "ProbeReceiver")
                    .addFlags(Intent.FLAG_INCLUDE_STOPPED_PACKAGES))
                SystemClock.sleep(1600)
                assertTrue(disabledAndStopped())
                assertTrue("A sticky service must not restart while disabled", noProcesses(target))
                assertEquals(stoppedPackets, acknowledgements(target))
                assertEquals(stoppedReceivers, counter(target, "receiver-count.txt"))
                waitFor("Unrelated app traffic continues while the target is disabled") {
                    acknowledgements(control)?.let { it >= controlPackets + 3 } == true && processesExist(control)
                }
                originalInternet.forEach { (pkg, permission) ->
                    assertEquals("Freeze must preserve existing permissions", permission,
                        pm.checkPermission(Manifest.permission.INTERNET, pkg))
                }

                val unfreeze = AppManager.changeFrozen(listOf(target), false,
                    mode = HailData.MODE_SHIZUKU_DISABLE)
                assertEquals(AppManager.resultMessage(unfreeze, false), setOf(target), unfreeze.changed)
                assertTrue(unfreeze.failed.isEmpty())
                assertEquals(PackageManager.COMPONENT_ENABLED_STATE_ENABLED, pm.getApplicationEnabledSetting(target))
                launch(target)
                waitFor("Enabling and launching restores service and TCP traffic") {
                    acknowledgements(target)?.let { it >= stoppedPackets + 3 } == true && processesExist(target) &&
                        counter(target, "receiver-count.txt")?.let { it > stoppedReceivers } == true
                }
                originalInternet.forEach { (pkg, permission) ->
                    assertEquals(permission, pm.checkPermission(Manifest.permission.INTERNET, pkg))
                }
                assertEquals(PackageManager.PERMISSION_GRANTED,
                    pm.checkPermission(Manifest.permission.INTERNET, context.packageName))
            }
        } finally {
            // Only disposable test packages are touched by shell setup/cleanup. The freeze
            // operation above always goes through Hail and its real shell-backed Shizuku service.
            originalSettings.forEach { (pkg, state) ->
                shell("am force-stop --user ${HPackages.myUserId} $pkg")
                val command = when (state) {
                    PackageManager.COMPONENT_ENABLED_STATE_ENABLED -> "enable"
                    PackageManager.COMPONENT_ENABLED_STATE_DISABLED -> "disable"
                    PackageManager.COMPONENT_ENABLED_STATE_DISABLED_USER -> "disable-user"
                    PackageManager.COMPONENT_ENABLED_STATE_DISABLED_UNTIL_USED -> "disable-until-used"
                    else -> "default-state"
                }
                shell("pm $command --user ${HPackages.myUserId} $pkg")
            }
            preferences.edit().putString(HailData.WORKING_MODE, originalMode).commit()
            device.pressHome()
        }
    }

    private fun component(pkg: String, name: String) = Intent().setComponent(
        ComponentName(pkg, "com.aistra.hail.testfixture.network.$name"))

    private fun launch(pkg: String) {
        context.startActivity(component(pkg, "ProbeActivity").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        assertTrue("Fixture activity became visible", device.wait(Until.hasObject(By.pkg(pkg)), 10_000))
    }

    private fun counter(pkg: String, file: String) = shell("run-as $pkg cat files/$file").toLongOrNull()
    private fun acknowledgements(pkg: String) = counter(pkg, "network-acks.txt")
    private fun processesExist(pkg: String) = shell("pidof $pkg").isNotEmpty() && shell("pidof $pkg:worker").isNotEmpty()
    private fun noProcesses(pkg: String) = shell("pidof $pkg $pkg:worker").isEmpty()

    private fun disabledAndStopped(): Boolean {
        val info = pm.getApplicationInfo(target, PackageManager.MATCH_DISABLED_COMPONENTS)
        return !info.enabled && info.flags and ApplicationInfo.FLAG_STOPPED != 0 &&
            pm.getApplicationEnabledSetting(target) == PackageManager.COMPONENT_ENABLED_STATE_DISABLED_USER
    }

    private fun selectShizukuDisable() {
        requireNotNull(device.wait(Until.findObject(By.res(context.packageName, "nav_settings")), 12_000)).click()
        requireNotNull(device.wait(Until.findObject(By.text(context.getString(R.string.working_mode))), 12_000)).click()
        requireNotNull(device.wait(Until.findObject(By.text(context.getString(R.string.mode_shizuku_disable))), 12_000)).click()
        if (Shizuku.checkSelfPermission() != PackageManager.PERMISSION_GRANTED) {
            requireNotNull(device.wait(Until.findObject(By.pkg("moe.shizuku.privileged.api")
                .text(Pattern.compile("Allow all the time", Pattern.CASE_INSENSITIVE))), 12_000)).click()
        }
        waitFor("Hail saved the authorized Shizuku disable mode") {
            HailData.workingMode == HailData.MODE_SHIZUKU_DISABLE && HShizuku.isAuthorized()
        }
        assertEquals("This scenario uses the real ADB identity", 2000, Shizuku.getUid())
    }

    private fun shell(command: String) = ParcelFileDescriptor.AutoCloseInputStream(
        instrumentation.uiAutomation.executeShellCommand(command)).bufferedReader().use { it.readText().trim() }

    private fun waitFor(message: String, predicate: () -> Boolean) {
        val deadline = SystemClock.elapsedRealtime() + 12_000
        while (!predicate() && SystemClock.elapsedRealtime() < deadline) SystemClock.sleep(100)
        assertTrue(message, predicate())
    }
}
