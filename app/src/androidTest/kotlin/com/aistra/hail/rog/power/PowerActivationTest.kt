package com.aistra.hail.rog.power

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.ParcelFileDescriptor
import android.os.PowerManager
import android.os.SystemClock
import android.provider.Settings
import android.util.Log
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.Until
import com.aistra.hail.charging.AsusGlobalModeProfile
import com.aistra.hail.firewall.firewall.ForegroundTaskProbe
import com.aistra.hail.rog.RogDevice
import com.aistra.hail.rog.RogPowerControls
import com.aistra.hail.ui.main.MainActivity
import com.aistra.hail.utils.ShizukuConnection
import java.util.regex.Pattern
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import rikka.shizuku.Shizuku

/**
 * A marked app is opened by the system, never through Hail, on a disposable Android 16 emulator.
 * App detection, Shizuku, the settings provider and Battery Saver are real. Only the phone's identity
 * and the ASUS service behind its settings are absent, so this does not verify the ASUS hardware mode.
 */
@RunWith(AndroidJUnit4::class)
class PowerActivationTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context: Context = instrumentation.targetContext
    private val marked = "com.aistra.hail.testfixture.network"
    private val other = "com.aistra.hail.testfixture.networkcontrol"
    private val activity = "com.aistra.hail.testfixture.network.FirewallProbeActivity"

    private fun shell(command: String): String = ParcelFileDescriptor.AutoCloseInputStream(
        instrumentation.uiAutomation.executeShellCommand(command)
    ).bufferedReader().use { it.readText().trim() }

    private fun selectors() = listOf(shell("settings get global asus_sys_mode"),
        shell("settings get system asus_power_saver_mode"), shell("settings get global asus_gamemode")).joinToString("/")
    private val saver get() = context.getSystemService(PowerManager::class.java).isPowerSaveMode
    private fun restriction() = RogPowerControls.parseMode(shell("cmd appops get --user 0 $marked RUN_ANY_IN_BACKGROUND"))
    private fun evidence() = "selectors=${selectors()} saver=$saver state=${BatterySaverRuntime.state.value}\n${AsusModeTrace.read(context)}"

    private suspend fun await(what: String, limitMs: Long, done: () -> Boolean): Long {
        val start = SystemClock.elapsedRealtime()
        while (!done()) {
            if (SystemClock.elapsedRealtime() - start > limitMs) fail("$what did not happen in $limitMs ms: ${evidence()}")
            delay(100)
        }
        return SystemClock.elapsedRealtime() - start
    }

    private fun open(pkg: String) = shell("am start -W -n $pkg/$activity")

    @Before fun prepare() = runBlocking<Unit> {
        check(InstrumentationRegistry.getArguments().getString("hailCiFixtures") == "true")
        check(shell("getprop ro.kernel.qemu") == "1" || shell("getprop ro.boot.qemu") == "1")
        shell("settings put global asus_sys_mode 9")
        shell("settings put system asus_power_saver_mode 9")
        shell("settings put global asus_gamemode 0")
        // Android refuses Battery Saver on a charger, and the emulator starts on one.
        shell("dumpsys battery unplug")
        RogDevice.posedFingerprint = AsusGlobalModeProfile.FINGERPRINT
        withTimeout(15_000) { while (!Shizuku.pingBinder()) delay(100) }
        if (Shizuku.checkSelfPermission() != PackageManager.PERMISSION_GRANTED) {
            ActivityScenario.launch(MainActivity::class.java).use {
                Shizuku.requestPermission(9149)
                requireNotNull(UiDevice.getInstance(instrumentation).wait(Until.findObject(By.pkg("moe.shizuku.privileged.api")
                    .text(Pattern.compile("Allow all the time", Pattern.CASE_INSENSITIVE))), 12_000)).click()
                withTimeout(12_000) {
                    while (Shizuku.checkSelfPermission() != PackageManager.PERMISSION_GRANTED) delay(100)
                }
            }
        }
        ShizukuConnection.refresh()
        assertTrue("Shizuku must be authorized as shell", RogPowerControls.nativeProfileAvailable)
    }

    @After fun restore() = runBlocking<Unit> {
        if (BatterySaverRuntime.state.value.apps.isNotEmpty()) BatterySaverRuntime.selectMany(context, listOf(marked), false)
        shell("am force-stop $marked"); shell("am force-stop $other")
        shell("cmd power set-mode 0"); shell("dumpsys battery reset")
        for (key in listOf("global asus_sys_mode", "system asus_power_saver_mode", "global asus_gamemode")) shell("settings delete $key")
        RogDevice.posedFingerprint = null
    }

    @Test fun openingAMarkedAppAppliesUltraDurableAndLeavingRestoresTheSettings() = runBlocking<Unit> {
        // Hail is on screen while the user marks the app, as on a phone.
        context.startActivity(requireNotNull(context.packageManager.getLaunchIntentForPackage(context.packageName))
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        delay(3_000)
        BatterySaverRuntime.initialize(context)
        assertEquals(evidence(), 1, BatterySaverRuntime.selectMany(context, listOf(marked), true).changed)
        await("Background restriction of the marked app", 30_000) {
            BatterySaverRuntime.state.value.backgroundPending == 0 && restriction() == "ignore"
        }
        open(other)
        delay(5_000)
        assertEquals("An unmarked app must change nothing: ${evidence()}", "9/9/0", selectors())
        assertFalse(evidence(), saver)
        assertEquals("Vendor settings are readable without a command", "9",
            Settings.Global.getString(context.contentResolver, "asus_sys_mode"))

        for (visit in 1..2) {
            open(marked)
            val selected = await("Ultra Durable on visit $visit", 15_000) { selectors() == "11/11/0" }
            val confirmed = await("Confirmation on visit $visit", 15_000) { BatterySaverRuntime.state.value.ultraConfirmed }
            await("Battery Saver on visit $visit", 20_000) { saver }
            Log.i(TAG, "visit $visit: selectors after $selected ms, confirmed $confirmed ms later")
            // Hail's own command must recognize the same app when the firewall helper cannot be used.
            assertEquals(ForegroundTaskProbe.Observation.Focused(marked),
                ForegroundTaskProbe.classify(RogPowerControls.foregroundTask()))
            delay(8_000)
            assertEquals("Ultra Durable must stay on: ${evidence()}", "11/11/0", selectors())
            open(other)
            val restored = await("Restoration on visit $visit", 40_000) {
                selectors() == "9/9/0" && !saver && PowerOwnershipJournal(context).read().isEmpty()
            }
            Log.i(TAG, "visit $visit: everything restored after $restored ms")
        }
        BatterySaverRuntime.selectMany(context, listOf(marked), false)
        await("Removal of the background restriction", 30_000) { restriction() != "ignore" }
        Log.i(TAG, evidence())
    }

    private companion object { const val TAG = "HailPowerActivation" }
}
