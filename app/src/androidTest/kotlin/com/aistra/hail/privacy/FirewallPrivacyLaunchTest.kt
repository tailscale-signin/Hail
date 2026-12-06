package com.aistra.hail.privacy

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.os.Build
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import androidx.preference.PreferenceManager
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.Until
import com.aistra.hail.app.AppManager
import com.aistra.hail.app.HailApi
import com.aistra.hail.app.HailData
import com.aistra.hail.firewall.FirewallMode
import com.aistra.hail.firewall.WorkingMode
import com.aistra.hail.firewall.firewall.ForegroundTaskProbe
import com.aistra.hail.firewall.firewall.ForegroundTaskWatcher
import com.aistra.hail.firewall.firewall.PerUidFirewall
import com.aistra.hail.firewall.privacy.FirewallPrivacy
import com.aistra.hail.firewall.services.ForegroundDetectionService
import com.aistra.hail.firewall.ui.FirewallOperations
import com.aistra.hail.firewall.ui.MainActivity as FirewallSettings
import com.aistra.hail.firewall.utils.FirewallUtils
import com.aistra.hail.firewall.utils.FreezeFirewall
import com.aistra.hail.ui.api.InternalActionActivity
import com.aistra.hail.ui.captureResultToastTextElements
import com.aistra.hail.ui.main.MainActivity
import com.aistra.hail.utils.HPackages
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import rikka.shizuku.Shizuku
import java.util.regex.Pattern

/** Actual rendered toasts and kernel readback, restricted to the disposable CI emulator. */
@RunWith(AndroidJUnit4::class)
class FirewallPrivacyLaunchTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val device = UiDevice.getInstance(instrumentation)
    private val pm = context.packageManager
    private val prefs = context.getSharedPreferences(FirewallSettings.PREF_NAME, Context.MODE_PRIVATE)
    private val hailPrefs = PreferenceManager.getDefaultSharedPreferences(context)
    private val network = "com.aistra.hail.testfixture.network"
    private val launcher = "com.aistra.hail.testfixture.one"

    // Android S+ SystemUIToast adds the app icon's contentDescription to the
    // accessibility event; R has no app icon. Keep the label separate from the
    // exact message: extra text, newlines or duplicate events must still fail.
    private val expectedFirewallToast
        get() = listOf(buildList {
            add("Firewall enabled")
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                add(pm.getApplicationLabel(context.applicationInfo).toString())
            }
        })

    @Test fun externalLaunchShowsOneExactToastWithoutIdlePolling() = runBlocking {
        fixtureSession {
            enable(network)
            await("The event-only observer is connected") {
                ForegroundTaskWatcher.isActive && ForegroundTaskWatcher.observationOnly
            }
            val messages = captureResultToastTextElements(instrumentation, context.packageName) { launchNetwork() }
            assertEquals("One toast with the exact message and the app icon's label", expectedFirewallToast, messages)
            assertEquals(2, PerUidFirewall.readRule(context, uid(network), 9))
            await("Observer received the visible fixture") { ForegroundTaskProbe.query(context) == network }
            val sample = ForegroundTaskWatcher.lastSampleAt
            assertTrue(sample > 0)
            // The old lease watcher emits every three seconds. A toast-only observer must
            // stay idle without those repeated reads while this same task remains visible.
            delay(3_600)
            assertTrue(ForegroundTaskWatcher.isActive)
            assertEquals("An idle toast-only observer does not poll foreground tasks", sample,
                ForegroundTaskWatcher.lastSampleAt)
        }
    }

    @Test fun hailShortcutThawPreservesManualProtectionAndNotifiesAgain() = runBlocking {
        fixtureSession {
            enable(launcher)
            val frozen = AppManager.changeFrozen(listOf(launcher), true, mode = HailData.MODE_SHIZUKU_DISABLE)
            assertTrue(frozen.toString(), frozen.reachedTarget(launcher, true) && frozen.firewallFailures.isEmpty())
            assertFalse("An existing manual deny must not become freeze-owned", launcher in FreezeFirewall.owners(context))
            assertEquals(2, PerUidFirewall.readRule(context, uid(launcher), 9))

            val thawed = captureResultToastTextElements(instrumentation, context.packageName) { launchThroughHail() }
            assertEquals("The real shortcut path thaws, launches and reports the retained manual deny once",
                expectedFirewallToast, thawed)
            assertTrue(pm.getApplicationInfo(launcher, 0).enabled)
            assertEquals("Unfreezing preserves the separately enabled manual firewall", 2,
                PerUidFirewall.readRule(context, uid(launcher), 9))

            openHail()
            val reopened = captureResultToastTextElements(instrumentation, context.packageName) { launchThroughHail() }
            assertEquals("A later shortcut launch is neither lost nor duplicated by its task callback",
                expectedFirewallToast, reopened)
        }
    }

    @Test fun optOutAndStaleKernelRulesSuppressProtectionToasts() = runBlocking {
        fixtureSession {
            enable(network)
            FirewallPrivacy.setLaunchToastEnabled(context, false)
            await("Opting out stops the toast-only observer") { !ForegroundTaskWatcher.isActive }
            val disabled = captureResultToastTextElements(instrumentation, context.packageName) { launchNetwork() }
            assertTrue("Opted-out notifications stay silent", disabled.isEmpty())
            assertEquals("Disabling the toast must not remove network protection", 2,
                PerUidFirewall.readRule(context, uid(network), 9))

            openHail()
            FirewallPrivacy.setLaunchToastEnabled(context, true)
            await("The event observer resumes only after opting back in") {
                ForegroundTaskWatcher.isActive && ForegroundTaskWatcher.observationOnly
            }
            // A separate writer changes this disposable fixture's live rule after Hail's
            // saved evidence was captured. The toast must read the actual rule again.
            shell("cmd connectivity set-package-networking-enabled true $network")
            assertEquals(0, PerUidFirewall.readRule(context, uid(network), 9))
            assertTrue("The test retains stale cached evidence deliberately", network in FreezeFirewall.activeKeys(context))
            val stale = captureResultToastTextElements(instrumentation, context.packageName) { launchNetwork() }
            assertTrue("Cached selection/evidence never produces a false protection toast", stale.isEmpty())
            assertEquals("The notification check is read-only and cannot restore the deny", 0,
                PerUidFirewall.readRule(context, uid(network), 9))
        }
    }

    private suspend fun enable(pkg: String) {
        prefs.edit().putStringSet(FirewallSettings.KEY_SELECTED_APPS, setOf(pkg)).commit()
        val result = FirewallUtils.toggleResult(context, prefs, true)
        assertTrue(result.diagnosticSummary(), result.success && result.errors.isEmpty())
        assertEquals(2, PerUidFirewall.readRule(context, uid(pkg), 9))
    }

    private fun launchNetwork() {
        context.startActivity(Intent().setComponent(ComponentName(network,
            "com.aistra.hail.testfixture.network.ProbeActivity")).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        assertTrue("The external fixture is visible", device.wait(Until.hasObject(By.pkg(network)), 10_000))
    }

    private fun launchThroughHail() {
        context.startActivity(Intent(context, InternalActionActivity::class.java)
            .setAction(HailApi.ACTION_LAUNCH)
            .putExtra(HailData.KEY_PACKAGE, launcher)
            .putExtra(HailApi.EXTRA_ORIGIN, HailApi.SHORTCUT)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        assertTrue("Hail's real shortcut opens the fixture", device.wait(Until.hasObject(By.pkg(launcher)), 12_000))
    }

    private fun openHail() {
        context.startActivity(Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        assertTrue(device.wait(Until.hasObject(By.pkg(context.packageName)), 10_000))
    }

    private suspend fun fixtureSession(block: suspend () -> Unit) {
        assumeTrue(InstrumentationRegistry.getArguments().getString("hailCiFixtures") == "true")
        assertEquals("com.aistra.hail.debug", context.packageName)
        assertTrue("Kernel policy fixtures require a disposable emulator",
            shell("getprop ro.kernel.qemu") == "1" || shell("getprop ro.boot.qemu") == "1")
        val original = prefs.all.toMap()
        val originalHail = hailPrefs.all.toMap()
        val enabled = listOf(network, launcher).associateWith(pm::getApplicationEnabledSetting)
        var originalChain: Boolean? = null
        var fixtureStarted = false
        hailPrefs.edit().putString(HailData.WORKING_MODE, HailData.MODE_SHIZUKU_DISABLE)
            .putBoolean(HailData.BIOMETRIC_LOGIN, false).putBoolean(HailData.AUTO_FREEZE_AFTER_LOCK, false).commit()
        ActivityScenario.launch(MainActivity::class.java).use {
            await("The real Shizuku binder is available") { Shizuku.pingBinder() }
            if (Shizuku.checkSelfPermission() != PackageManager.PERMISSION_GRANTED) {
                Shizuku.requestPermission(9156)
                requireNotNull(device.wait(Until.findObject(By.pkg("moe.shizuku.privileged.api")
                    .text(Pattern.compile("Allow all the time", Pattern.CASE_INSENSITIVE))), 12_000)).click()
            }
            await("The test uses an authorized shell-backed Shizuku") {
                Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED && Shizuku.getUid() == 2000
            }
            prefs.edit().clear().putString(FirewallSettings.KEY_WORKING_MODE, WorkingMode.SHIZUKU.name)
                .putString(FirewallSettings.KEY_FIREWALL_MODE, FirewallMode.DEFAULT.name)
                .putBoolean(FirewallPrivacy.KEY_LAUNCH_TOAST, true).commit()
            try {
                originalChain = PerUidFirewall.chainEnabled(context)
                assertNotNull("Live kernel readback must be available", originalChain)
                for (pkg in enabled.keys) {
                    assertEquals("The disposable fixture must start without an existing UID deny: $pkg",
                        0, PerUidFirewall.readRule(context, uid(pkg), 9))
                }
                fixtureStarted = true
                for (pkg in enabled.keys) {
                    shell("pm enable --user ${HPackages.myUserId} $pkg")
                    shell("am force-stop --user ${HPackages.myUserId} $pkg")
                }
                block()
            } finally {
                try {
                    if (fixtureStarted) {
                        FirewallPrivacy.setLaunchToastEnabled(context, false)
                        for (pkg in enabled.keys) {
                            AppManager.changeFrozen(listOf(pkg), false, mode = HailData.MODE_SHIZUKU_DISABLE)
                            FreezeFirewall.disableExplicitly(context, pkg)
                        }
                        context.stopService(Intent(context, ForegroundDetectionService::class.java))
                        FirewallOperations.toggle(context, false).await()
                        await("Fixture controls finish before cleanup", 30_000) {
                            !FirewallOperations.state.value.busy && !FirewallOperations.hasPendingControls(context)
                        }
                        PerUidFirewall.setChainEnabled(context, false)
                        for ((pkg, state) in enabled) {
                            shell("cmd connectivity set-package-networking-enabled true $pkg")
                            shell("am force-stop --user ${HPackages.myUserId} $pkg")
                            val command = when (state) {
                                PackageManager.COMPONENT_ENABLED_STATE_DISABLED -> "disable"
                                PackageManager.COMPONENT_ENABLED_STATE_DISABLED_USER -> "disable-user"
                                PackageManager.COMPONENT_ENABLED_STATE_DISABLED_UNTIL_USED -> "disable-until-used"
                                PackageManager.COMPONENT_ENABLED_STATE_ENABLED -> "enable"
                                else -> "default-state"
                            }
                            shell("pm $command --user ${HPackages.myUserId} $pkg")
                        }
                        shell("cmd connectivity set-chain3-enabled ${requireNotNull(originalChain)}")
                        assertEquals("Cleanup restores the observed chain state", originalChain,
                            PerUidFirewall.chainEnabled(context))
                    }
                } finally {
                    restore(prefs, original)
                    restore(hailPrefs, originalHail)
                }
            }
        }
    }

    private fun uid(pkg: String) = pm.getApplicationInfo(pkg, 0).uid
    private fun shell(command: String) = ParcelFileDescriptor.AutoCloseInputStream(
        instrumentation.uiAutomation.executeShellCommand(command)).bufferedReader().use { it.readText().trim() }

    private suspend fun await(message: String, timeout: Long = 12_000, predicate: suspend () -> Boolean) {
        val until = SystemClock.elapsedRealtime() + timeout
        while (SystemClock.elapsedRealtime() < until) {
            if (predicate()) return
            delay(100)
        }
        assertTrue(message, predicate())
    }

    @Suppress("UNCHECKED_CAST")
    private fun restore(target: SharedPreferences, snapshot: Map<String, Any?>) {
        target.edit().clear().apply {
            for ((key, value) in snapshot) when (value) {
                is String -> putString(key, value)
                is Boolean -> putBoolean(key, value)
                is Int -> putInt(key, value)
                is Long -> putLong(key, value)
                is Float -> putFloat(key, value)
                is Set<*> -> putStringSet(key, value as Set<String>)
            }
        }.commit()
    }
}
