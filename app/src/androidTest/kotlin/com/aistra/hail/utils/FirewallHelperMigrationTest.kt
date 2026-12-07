package com.aistra.hail.utils

import android.content.ComponentName
import android.content.Context
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.os.IBinder
import android.os.ParcelFileDescriptor
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.Until
import com.aistra.hail.ui.main.MainActivity
import java.util.regex.Pattern
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import com.aistra.hail.firewall.firewall.ForegroundTaskWatcher
import com.aistra.hail.firewall.firewall.PerUidFirewall
import com.aistra.hail.firewall.shizuku.IShizuWallUserService
import com.aistra.hail.firewall.shizuku.ShizukuUserServiceManager
import com.aistra.hail.firewall.shizuku.ShizuWallUserService
import com.aistra.hail.firewall.ui.MainActivity as FirewallSettings
import com.aistra.hail.firewall.utils.FirewallUtils
import com.aistra.hail.firewall.utils.FreezeFirewall
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import rikka.shizuku.Shizuku

/**
 * Actual Shizuku Binder lifecycle on a disposable emulator. The 4607 record uses
 * the candidate's compatible AIDL implementation, not the historical APK bytes.
 * Each method is launched in a separate app process by the CI script.
 */
@RunWith(AndroidJUnit4::class)
class FirewallHelperMigrationTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val prefs = context.getSharedPreferences(FirewallSettings.PREF_NAME, Context.MODE_PRIVATE)
    private val legacyVersion = 4607
    private val currentVersion = 4713

    private fun shell(command: String): String = ParcelFileDescriptor.AutoCloseInputStream(
        instrumentation.uiAutomation.executeShellCommand(command)
    ).bufferedReader().use { it.readText().trim() }

    private suspend fun requireDisposableIdleFixture(allowInitialConsent: Boolean = false) {
        check(InstrumentationRegistry.getArguments().getString("hailCiFixtures") == "true")
        check(context.packageName == "com.aistra.hail.debug")
        check(shell("getprop ro.kernel.qemu") == "1" || shell("getprop ro.boot.qemu") == "1")
        withTimeout(15_000) {
            while (!Shizuku.pingBinder()) delay(100)
        }
        // A clean migration emulator has not yet run the system-app consent tests.
        // Grant only through the ordinary Shizuku UI, and only in the seed scenario.
        if (allowInitialConsent && Shizuku.checkSelfPermission() != PackageManager.PERMISSION_GRANTED) {
            ActivityScenario.launch(MainActivity::class.java).use {
                Shizuku.requestPermission(9148)
                val device = UiDevice.getInstance(instrumentation)
                requireNotNull(device.wait(Until.findObject(By.pkg("moe.shizuku.privileged.api")
                    .text(Pattern.compile("Allow all the time", Pattern.CASE_INSENSITIVE))), 12_000)).click()
                withTimeout(12_000) {
                    while (Shizuku.checkSelfPermission() != PackageManager.PERMISSION_GRANTED) delay(100)
                }
            }
        }
        assertEquals(PackageManager.PERMISSION_GRANTED, Shizuku.checkSelfPermission())
        assertEquals(2000, Shizuku.getUid())
        assertTrue("Version reporting requires Shizuku 13+", Shizuku.getVersion() >= 13)
        assertFalse(prefs.getBoolean(FirewallSettings.KEY_FIREWALL_ENABLED, false))
        assertFalse(FirewallUtils.loadFirewallEnabled(prefs))
        assertFalse(PerUidFirewall.hasRecoveryState(context))
        assertTrue(FreezeFirewall.tracked(context).isEmpty())
        assertFalse(ForegroundTaskWatcher.isActive)
        assertNull("No app-side cached helper may precede this test", ShizukuUserServiceManager.peek())
    }

    private data class Observed(val version: Int, val helper: IShizuWallUserService)

    // Probe does not create a helper. Detaching is deliberately non-destructive.
    private suspend fun connect(version: Int, create: Boolean): Observed? {
        val args = Shizuku.UserServiceArgs(ComponentName(context.packageName, ShizuWallUserService::class.java.name))
            .daemon(true).processNameSuffix("uidfw").debuggable(true).version(version)
        val ready = CompletableDeferred<IShizuWallUserService>()
        val connection = object : ServiceConnection {
            override fun onServiceConnected(name: ComponentName?, binder: IBinder?) {
                if (binder != null && binder.pingBinder()) {
                    ready.complete(IShizuWallUserService.Stub.asInterface(binder))
                }
            }

            override fun onServiceDisconnected(name: ComponentName?) = Unit
        }
        try {
            // Shizuku dispatches connection callbacks on the main looper.
            val observed = withContext(Dispatchers.Main) {
                if (create) {
                    Shizuku.bindUserService(args, connection)
                    version
                } else Shizuku.peekUserService(args, connection)
            }
            if (observed == -1) return null
            assertTrue("Unexpected helper version response", observed >= 0)
            return Observed(observed, withTimeout(15_000) { ready.await() })
        } finally {
            withContext(Dispatchers.Main) { Shizuku.unbindUserService(args, connection, false) }
        }
    }

    @Test fun prepareIdleLegacyVersionRecord() = runBlocking {
        requireDisposableIdleFixture(allowInitialConsent = true)
        // This is only the fixture helper. Never replace unknown revisions or a
        // helper with a live journal, manual intent, automatic owners or leases.
        val previous = connect(currentVersion, create = false)
        if (previous != null) {
            assertTrue(previous.version == legacyVersion || previous.version == currentVersion)
            assertEquals("OK", previous.helper.finishForegroundLeases())
            previous.helper.stopForegroundWatch()
            assertFalse(PerUidFirewall.hasRecoveryState(context))
        }
        val seeded = requireNotNull(connect(legacyVersion, create = true))
        assertTrue(seeded.helper.asBinder().pingBinder())
        assertEquals(legacyVersion, requireNotNull(connect(currentVersion, create = false)).version)
    }

    @Test fun retainsLegacyHelperWhenManualIntentIsPending() = runBlocking {
        requireDisposableIdleFixture()
        val prior = requireNotNull(connect(currentVersion, create = false))
        assertEquals(legacyVersion, prior.version)
        val enabledKey = FirewallSettings.KEY_FIREWALL_ENABLED
        val elapsedKey = FirewallSettings.KEY_FIREWALL_SAVED_ELAPSED
        val hadEnabled = prefs.contains(enabledKey)
        val oldEnabled = prefs.getBoolean(enabledKey, false)
        val hadElapsed = prefs.contains(elapsedKey)
        val oldElapsed = prefs.getLong(elapsedKey, -1)
        try {
            assertTrue(prefs.edit().putBoolean(enabledKey, true).remove(elapsedKey).commit())
            assertFalse("Stored intent is not a verified active firewall", FirewallUtils.loadFirewallEnabled(prefs))
            val retained = requireNotNull(ShizukuUserServiceManager.obtain(context))
            assertEquals(prior.helper.asBinder(), retained.asBinder())
            assertEquals(legacyVersion, requireNotNull(connect(currentVersion, create = false)).version)
            assertTrue(prior.helper.asBinder().pingBinder())
        } finally {
            assertTrue(prefs.edit().apply {
                if (hadEnabled) putBoolean(enabledKey, oldEnabled) else remove(enabledKey)
                if (hadElapsed) putLong(elapsedKey, oldElapsed) else remove(elapsedKey)
            }.commit())
        }
    }

    @Test fun migratesIdleLegacyHelperAfterFreshProcess() = runBlocking {
        requireDisposableIdleFixture()
        val prior = requireNotNull(connect(currentVersion, create = false))
        assertEquals(legacyVersion, prior.version)
        val before = prior.helper.getFirewallChainState()
        val current = requireNotNull(ShizukuUserServiceManager.obtain(context))
        assertNotEquals("A new Binder is required", prior.helper.asBinder(), current.asBinder())
        assertEquals(currentVersion, requireNotNull(connect(currentVersion, create = false)).version)
        assertEquals("Migration must not change chain state", before, current.getFirewallChainState())
        // Read through the actual privileged Binder implementation. Older helpers
        // reject this system application UID even though explicit policy allows it.
        // This assertion never writes a system UID rule or acquires ownership.
        val systemRules = current.getUidFirewallRules(intArrayOf(9), intArrayOf(1000))
        assertEquals(1, systemRules.size)
        assertTrue("The upgraded helper must read a system UID: ${systemRules.single()}",
            systemRules.single() in setOf("OK 9:1000 0", "OK 9:1000 2"))
        assertFalse(PerUidFirewall.hasRecoveryState(context))
    }
}
