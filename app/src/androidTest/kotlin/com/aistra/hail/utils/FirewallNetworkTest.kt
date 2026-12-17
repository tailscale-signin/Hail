package com.aistra.hail.utils

import android.Manifest
import android.app.ActivityManager
import android.app.AppOpsManager
import android.app.Notification
import android.app.NotificationManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.os.Build
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import androidx.preference.PreferenceManager
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.runner.lifecycle.ActivityLifecycleCallback
import androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry
import androidx.test.runner.lifecycle.Stage
import androidx.test.uiautomator.By
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.Until
import androidx.work.WorkInfo
import androidx.work.WorkManager
import com.aistra.hail.HailApp
import com.aistra.hail.ui.main.MainActivity
import com.aistra.hail.firewall.FirewallMode
import com.aistra.hail.app.AppManager
import com.aistra.hail.app.HailData
import com.aistra.hail.app.AppInfo
import com.aistra.hail.app.HailApi
import com.aistra.hail.services.AutoFreezeService
import com.aistra.hail.work.AutoFreezeWorker
import com.aistra.hail.work.HWork
import com.aistra.hail.firewall.utils.FreezeFirewall
import com.aistra.hail.firewall.privacy.PrivacyEnforcementCoordinator
import com.aistra.hail.firewall.privacy.ForegroundPrivacyEvents
import com.aistra.hail.firewall.WorkingMode
import com.aistra.hail.firewall.firewall.PerUidFirewall
import com.aistra.hail.firewall.firewall.ForegroundTaskWatcher
import com.aistra.hail.firewall.daemon.SystemDaemon
import com.aistra.hail.firewall.shizuku.FirewallShizukuConnection
import com.aistra.hail.firewall.shizuku.IShizuWallUserService
import com.aistra.hail.firewall.shizuku.ShizukuShellExecutor
import com.aistra.hail.firewall.shizuku.ShizukuSnapshotRuleReader
import com.aistra.hail.firewall.shizuku.ShizukuUserServiceManager
import com.aistra.hail.firewall.services.ForegroundDetectionService
import com.aistra.hail.firewall.services.ScreenLockMonitorService
import com.aistra.hail.firewall.profiles.ProfileActivator
import com.aistra.hail.firewall.profiles.ProfilesStore
import com.aistra.hail.firewall.receivers.ProfileControlReceiver
import com.aistra.hail.firewall.receivers.NotificationActionReceiver
import com.aistra.hail.firewall.ui.FirewallOperations
import com.aistra.hail.firewall.utils.FirewallControlTrace
import com.aistra.hail.firewall.utils.FirewallOperationKind
import com.aistra.hail.firewall.utils.FirewallOperationReceipt
import com.aistra.hail.firewall.ui.MainActivity as FirewallSettings
import com.aistra.hail.firewall.utils.FirewallUtils
import com.aistra.hail.firewall.utils.ManualFirewallState
import com.aistra.hail.firewall.utils.FirewallProtectionState
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.withLock
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import rikka.shizuku.Shizuku
import java.util.regex.Pattern
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/** Actual network policy on the CI emulator; selected policy-only cases also support an opt-in test device. */
@RunWith(AndroidJUnit4::class)
class FirewallNetworkTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val device = UiDevice.getInstance(instrumentation)
    private val target = "com.aistra.hail.testfixture.network"
    private val control = "com.aistra.hail.testfixture.networkcontrol"
    private val pm = context.packageManager
    private val prefs = context.getSharedPreferences(FirewallSettings.PREF_NAME, Context.MODE_PRIVATE)
    private val targetUid get() = pm.getApplicationInfo(target, 0).uid
    private val controlUid get() = pm.getApplicationInfo(control, 0).uid

    @Test fun forceStopAutoFreezeRepeatsAfterExternalLaunchWithoutReopeningHail() = runBlocking {
        // This changes Hail's own usage-access mode and physically sleeps the device.
        // The broader fixtureSession physical-device opt-in does not authorize this case.
        assumeTrue("Screen-off automation uses only the disposable CI emulator",
            InstrumentationRegistry.getArguments().getString("hailCiFixtures") == "true")
        assertEquals("com.aistra.hail.debug", context.packageName)
        assertTrue("A fixture argument alone must not authorize a real device",
            shell("getprop ro.kernel.qemu") == "1" || shell("getprop ro.boot.qemu") == "1")
        assertTrue("Screen-state usage events are required", Build.VERSION.SDK_INT >= 30)

        val preferences = PreferenceManager.getDefaultSharedPreferences(context)
        val originalPreferences = preferences.all.toMap()
        var originalApps = emptyList<AppInfo>()
        instrumentation.runOnMainSync {
            originalApps = HailData.checkedList.map {
                AppInfo(it.packageName, it.pinned, it.whitelisted, it.tagIdList.toMutableList())
            }
        }
        val component = ComponentName(context, AutoFreezeService::class.java)
        val originalComponent = pm.getComponentEnabledSetting(component)
        val originalUsageMode = usageStatsPackageMode()
        val appOps = context.getSystemService(AppOpsManager::class.java)
        val originalEffectiveUsage = appOps.unsafeCheckOpNoThrow(AppOpsManager.OPSTR_GET_USAGE_STATS,
            android.os.Process.myUid(), context.packageName)
        val work = WorkManager.getInstance(context)
        val screenWorkName = HailApi.ACTION_FREEZE_ALL + ".screen_off"
        fun scheduled() = work.getWorkInfosForUniqueWork(screenWorkName).get(10, TimeUnit.SECONDS)
        assertTrue("The disposable fixture must not replace an existing screen-off job",
            scheduled().all { it.state.isFinished })
        assertTrue("No manual auto-freeze job may race the fixture selection",
            work.getWorkInfosForUniqueWork(HailApi.ACTION_FREEZE_ALL).get(10, TimeUnit.SECONDS)
                .all { it.state.isFinished })

        val lifecycle = ActivityLifecycleMonitorRegistry.getInstance()
        val hailResumes = AtomicInteger()
        val resumed = ActivityLifecycleCallback { activity, stage ->
            if (activity is MainActivity && stage == Stage.RESUMED) hailResumes.incrementAndGet()
        }
        var lifecycleObserved = false
        @Suppress("DEPRECATION")
        fun receiverRunning(): Boolean = context.getSystemService(ActivityManager::class.java)
            .getRunningServices(100).any { it.service == component && it.started && it.foreground }
        fun stopped(pkg: String): Boolean =
            pm.getApplicationInfo(pkg, 0).flags and ApplicationInfo.FLAG_STOPPED != 0

        // Use Android's shell activity entry, never Hail's thaw/launch implementation.
        suspend fun externalLaunch(pkg: String) {
            check(pkg == target || pkg == control)
            val response = shell("am start -W --user ${HPackages.myUserId} -n " +
                "$pkg/com.aistra.hail.testfixture.network.ProbeActivity")
            assertFalse(response, response.contains("Error:", ignoreCase = true))
            assertTrue("External fixture activity becomes visible",
                device.wait(Until.hasObject(By.pkg(pkg)), 10_000))
            waitFor("Android external launch clears force-stop for $pkg") { !stopped(pkg) }
        }

        try {
            fixtureSession {
                try {
                    // Isolate STOP behavior from the independent automatic UID-firewall policy.
                    assertTrue("The fixture must not borrow previous automatic ownership",
                        FreezeFirewall.tracked(context).isEmpty())
                    assertTrue(FreezeFirewall.setAutomaticEnabled(context, false))
                    shell("cmd appops set --user ${HPackages.myUserId} ${context.packageName} GET_USAGE_STATS allow")
                    waitFor("Hail's own usage-access grant is effective") { HSystem.checkOpUsageStats(context) }
                    // fixtureSession starts with stopped packages. Seed live candidates
                    // before configuring automation so the old implementation would start
                    // its first receiver too; the regression boundary is after cycle one.
                    externalLaunch(target)
                    externalLaunch(control)
                    openHail() // Configuration only; the no-reopen observation begins below.
                    instrumentation.runOnMainSync {
                        // Clearing is temporary: the full preference map and checked records are restored below.
                        assertTrue(preferences.edit().clear()
                            .putString(HailData.WORKING_MODE, HailData.MODE_SHIZUKU_STOP)
                            .putBoolean(HailData.AUTO_FREEZE_AFTER_LOCK, true)
                            .putFloat(HailData.AUTO_FREEZE_DELAY, 0f)
                            .putBoolean(HailData.SKIP_WHILE_CHARGING, false)
                            .putBoolean(HailData.SKIP_NOTIFYING_APP, false)
                            .putBoolean(HailData.SKIP_FOREGROUND_APP, false)
                            .putBoolean(HailData.REBOOT_SAFE_FREEZING, false).commit())
                        HailData.checkedList.clear()
                        HailData.checkedList.addAll(listOf(AppInfo(target), AppInfo(control)))
                        HailData.saveApps()
                    }
                    waitFor("The configured event receiver is running before the first lock", 20_000) {
                        receiverRunning()
                    }
                    instrumentation.runOnMainSync { lifecycle.addLifecycleCallback(resumed) }
                    lifecycleObserved = true
                    val observedRequests = mutableSetOf<java.util.UUID>()

                    for (cycle in 1..3) {
                        if (!device.isScreenOn) device.wakeUp()
                        device.pressMenu()
                        externalLaunch(target)
                        externalLaunch(control)
                        if (cycle == 1) {
                            // Both candidates must become stopped once. A selected foreground
                            // control in every cycle would hide the all-stopped receiver bug.
                            device.pressHome()
                            val home = requireNotNull(pm.resolveActivity(Intent(Intent.ACTION_MAIN)
                                .addCategory(Intent.CATEGORY_HOME), PackageManager.MATCH_DEFAULT_ONLY))
                                .activityInfo.packageName
                            assertFalse(home in setOf(target, control, context.packageName))
                            assertTrue(device.wait(Until.hasObject(By.pkg(home)), 10_000))
                        }
                        assertFalse(stopped(target))
                        assertFalse(stopped(control))
                        val before = scheduled().mapTo(hashSetOf()) { it.id }
                        device.sleep() // Real ACTION_SCREEN_OFF -> registered receiver -> WorkManager.
                        waitFor("Cycle $cycle has a real noninteractive screen") { !HSystem.isInteractive(context) }
                        var request: WorkInfo? = null
                        waitFor("Cycle $cycle enqueues a fresh screen-off worker", 30_000) {
                            val fresh = scheduled().filter { it.id !in before }
                            assertTrue("One physical lock must not enqueue duplicate work", fresh.size <= 1)
                            request = fresh.singleOrNull()
                            request != null
                        }
                        val id = requireNotNull(request).id
                        assertTrue("Each lock owns a new WorkManager request", observedRequests.add(id))
                        assertTrue(requireNotNull(request).tags.contains(AutoFreezeWorker::class.java.name))
                        waitFor("Cycle $cycle completes the actual AutoFreezeWorker", 30_000) {
                            work.getWorkInfoById(id).get(10, TimeUnit.SECONDS)?.state?.isFinished == true
                        }
                        assertEquals("Screen-off work must complete, not be skipped by a wake cancellation",
                            WorkInfo.State.SUCCEEDED, work.getWorkInfoById(id).get(10, TimeUnit.SECONDS)?.state)
                        waitFor("Cycle $cycle force-stops the background target") { stopped(target) }
                        val targetInfo = pm.getApplicationInfo(target, 0)
                        assertTrue("STOP leaves the app enabled", targetInfo.enabled)
                        assertEquals("STOP is not suspension", 0, targetInfo.flags and ApplicationInfo.FLAG_SUSPENDED)
                        if (cycle == 1) {
                            assertTrue("The launcher-first cycle stops every selected candidate", stopped(control))
                        } else {
                            assertFalse("Mandatory screen-off foreground protection preserves the selected control", stopped(control))
                            assertTrue("The protected control still has a live process", shell("pidof $control").isNotBlank())
                        }
                        // Drain the worker's asynchronous service-policy update while the
                        // first cycle still has all candidates stopped. Do not restart it.
                        val stableUntil = SystemClock.elapsedRealtime() + 1_500
                        while (SystemClock.elapsedRealtime() < stableUntil) {
                            assertTrue("The STOP event receiver survives cycle $cycle", receiverRunning())
                            delay(100)
                        }
                        assertEquals("No Hail activity was reopened between external launches and locks", 0, hailResumes.get())
                    }
                    assertEquals(3, observedRequests.size)
                } finally {
                    // Drain fixture work before restoring a selection that could contain unrelated apps.
                    instrumentation.runOnMainSync {
                        preferences.edit().putBoolean(HailData.AUTO_FREEZE_AFTER_LOCK, false).commit()
                        HailApp.app.setAutoFreezeService(autoFreezeAfterLock = false)
                    }
                    HWork.cancelScreenOffAutoFreeze().result.get(15, TimeUnit.SECONDS)
                    waitFor("Fixture screen-off jobs are terminal before restoring checked apps", 20_000) {
                        scheduled().all { it.state.isFinished }
                    }
                    waitFor("Fixture event receiver is stopped before restoring preferences", 20_000) { !receiverRunning() }
                    if (lifecycleObserved) {
                        instrumentation.runOnMainSync { lifecycle.removeLifecycleCallback(resumed) }
                        lifecycleObserved = false
                    }
                }
            }
        } finally {
            if (lifecycleObserved) instrumentation.runOnMainSync { lifecycle.removeLifecycleCallback(resumed) }
            try {
                if (!device.isScreenOn) device.wakeUp()
                device.pressMenu()
            } finally {
                try {
                    shell("cmd appops set --user ${HPackages.myUserId} ${context.packageName} GET_USAGE_STATS $originalUsageMode")
                } finally {
                    instrumentation.runOnMainSync {
                        HailData.checkedList.clear()
                        HailData.checkedList.addAll(originalApps)
                        restore(originalPreferences, preferences)
                        pm.setComponentEnabledSetting(component, originalComponent, PackageManager.DONT_KILL_APP)
                        HailApp.app.setAutoFreezeService()
                    }
                }
            }
            assertEquals("Restore Hail's original effective usage-access mode", originalEffectiveUsage,
                appOps.unsafeCheckOpNoThrow(AppOpsManager.OPSTR_GET_USAGE_STATS,
                    android.os.Process.myUid(), context.packageName))
        }
    }

    @Test fun automaticPreferenceOffPreservesManualAndLockdownRules() = runBlocking {
        fixtureSession {
            try {
                val frozen = AppManager.changeFrozen(listOf(target, control), true, mode = HailData.MODE_SHIZUKU_DISABLE)
                assertTrue(frozen.toString(), frozen.reachedTarget(target, true) && frozen.reachedTarget(control, true))
                assertTrue(FreezeFirewall.owners(context).containsAll(setOf(target, control)))
                prefs.edit().putStringSet(FirewallSettings.KEY_SELECTED_APPS, setOf(target)).commit()
                val manual = FirewallUtils.toggleResult(context, prefs, true)
                assertTrue(manual.diagnosticSummary(), manual.success)
                val lockdown = PrivacyEnforcementCoordinator.acquireLockdown(context, setOf(control))
                assertTrue(lockdown.failed.toString(), lockdown.failed.isEmpty())

                // A previously applied deny may still be a pending manual request after
                // interrupted activation. The legacy enabled flag is not its ownership.
                FirewallUtils.stateLock.withLock {
                    ManualFirewallState.recordRequest(prefs, setOf(target), emptySet(), intent = true)
                    assertTrue(prefs.edit().putBoolean(FirewallSettings.KEY_FIREWALL_ENABLED, false).commit())
                }
                assertFalse(FirewallUtils.loadFirewallEnabled(prefs))
                assertEquals(setOf(target), ManualFirewallState.pendingBlocks(prefs))

                assertTrue(FreezeFirewall.setAutomaticEnabled(context, false))
                assertFalse(FreezeFirewall.automaticEnabled(context))
                val cleanup = FreezeFirewall.reconcile(context, setOf(target, control), emptySet())
                assertTrue(cleanup.errors.toString(), cleanup.errors.isEmpty())
                assertTrue(FreezeFirewall.owners(context).isEmpty())
                assertTrue(FreezeFirewall.retryKeys(context).isEmpty())
                assertEquals(setOf(target), prefs.getStringSet(FirewallSettings.KEY_SELECTED_APPS, emptySet()))
                assertTrue(ManualFirewallState.intent(prefs))
                // Reconciliation may already have promoted pending manual evidence to
                // verified evidence. Ownership and kernel readback must survive either way.
                assertEquals(setOf(target), ManualFirewallState.requestedKeys(prefs))
                assertTrue(target in (ManualFirewallState.pendingBlocks(prefs) + ManualFirewallState.verifiedKeys(prefs)))
                assertEquals(setOf(control), PrivacyEnforcementCoordinator.lockdownKeys(context))
                assertEquals("The manual rule survives automatic Off", 2, PerUidFirewall.readRule(context, targetUid, 9))
                assertEquals("The lockdown rule survives automatic Off", 2, PerUidFirewall.readRule(context, controlUid, 9))

                val manualOff = FirewallUtils.toggleResult(context, prefs, false)
                assertTrue(manualOff.diagnosticSummary(), manualOff.success)
                assertEquals(0, PerUidFirewall.readRule(context, targetUid, 9))
                assertTrue(FreezeFirewall.onTransition(context, setOf(target), true).isEmpty())
                assertFalse("Delayed freeze callbacks cannot reacquire after Off", target in FreezeFirewall.owners(context))
                assertEquals(0, PerUidFirewall.readRule(context, targetUid, 9))

                assertTrue(FreezeFirewall.setAutomaticEnabled(context, true))
                assertFalse("Re-enable does not infer a frozen-app inventory", target in FreezeFirewall.owners(context))
                assertEquals(0, PerUidFirewall.readRule(context, targetUid, 9))
                assertFalse("The fixture remains frozen for a fresh confirmed transition", pm.getApplicationInfo(target, 0).enabled)
                assertTrue(FreezeFirewall.onTransition(context, setOf(target), true).isEmpty())
                assertTrue(target in FreezeFirewall.owners(context))
                assertEquals(2, PerUidFirewall.readRule(context, targetUid, 9))
            } finally {
                assertTrue(FreezeFirewall.setAutomaticEnabled(context, false))
                FreezeFirewall.reconcile(context, emptySet(), emptySet(), setOf(target, control))
                PrivacyEnforcementCoordinator.releaseLockdown(context, setOf(control))
                AppManager.changeFrozen(listOf(target, control), false, mode = HailData.MODE_SHIZUKU_DISABLE)
                FreezeFirewall.setAutomaticEnabled(context, true)
            }
        }
    }

    @Test fun automaticOffRetainsCleanupAcrossBackendLossAndRebootReadback() = runBlocking {
        fixtureSession {
            try {
                AppManager.changeFrozen(listOf(target), true, mode = HailData.MODE_SHIZUKU_DISABLE)
                assertTrue(target in FreezeFirewall.owners(context))
                assertEquals(2, PerUidFirewall.readRule(context, targetUid, 9))
                prefs.edit().putString(FirewallSettings.KEY_WORKING_MODE, WorkingMode.LADB.name).commit()
                assertFalse(FirewallUtils.checkBackendReady(context, false))
                assertTrue("Off is durably accepted without the backend", FreezeFirewall.setAutomaticEnabled(context, false))
                val unavailable = FreezeFirewall.reconcile(context, emptySet(), emptySet(), setOf(target))
                assertTrue(unavailable.errors.toString(), unavailable.errors.containsKey(target))
                assertTrue("Failed cleanup retains the original owner", target in FreezeFirewall.owners(context))
                assertTrue("Cleanup remains eligible on reconnect", target in FreezeFirewall.retryKeys(context))
                assertTrue(prefs.getStringSet("freeze_firewall_pending", emptySet()).orEmpty().isEmpty())
                assertFalse(target in FreezeFirewall.activeKeys(context))

                // Simulate reopening the saved Off state after Android advanced its boot counter.
                // No new deny may be acquired even when the package remains confirmed frozen.
                FirewallUtils.stateLock.withLock {
                    val currentBoot = android.provider.Settings.Global.getInt(context.contentResolver,
                        android.provider.Settings.Global.BOOT_COUNT, -1)
                    assertTrue(currentBoot >= 0)
                    prefs.edit().putInt("freeze_firewall_verified_boot", currentBoot - 1).commit()
                }
                FreezeFirewall.reconcile(context, setOf(target), emptySet())
                assertFalse(FreezeFirewall.automaticEnabled(context))
                assertTrue(prefs.getStringSet("freeze_firewall_pending", emptySet()).orEmpty().isEmpty())

                prefs.edit().putString(FirewallSettings.KEY_WORKING_MODE, WorkingMode.SHIZUKU.name).commit()
                assertTrue(FirewallUtils.checkBackendReady(context, false))
                val restored = FreezeFirewall.reconcile(context, emptySet(), emptySet(), setOf(target))
                assertTrue(restored.errors.toString(), restored.errors.isEmpty())
                assertFalse(target in FreezeFirewall.tracked(context))
                assertEquals("Cleanup does not need to thaw the app", 0, PerUidFirewall.readRule(context, targetUid, 9))
                assertFalse(pm.getApplicationInfo(target, 0).enabled)
                assertTrue(FreezeFirewall.onTransition(context, setOf(target), true).isEmpty())
                assertEquals(0, PerUidFirewall.readRule(context, targetUid, 9))
            } finally {
                prefs.edit().putString(FirewallSettings.KEY_WORKING_MODE, WorkingMode.SHIZUKU.name).commit()
                FreezeFirewall.setAutomaticEnabled(context, false)
                FreezeFirewall.reconcile(context, emptySet(), emptySet(), setOf(target, control))
                AppManager.changeFrozen(listOf(target, control), false, mode = HailData.MODE_SHIZUKU_DISABLE)
                FreezeFirewall.setAutomaticEnabled(context, true)
            }
        }
    }

    @Test fun notificationAllowsReleaseOnlyManualOwnershipThroughTheQueue() = runBlocking {
        fixtureSession {
            try {
                val frozen = AppManager.changeFrozen(listOf(target), true, mode = HailData.MODE_SHIZUKU_DISABLE)
                assertTrue(frozen.toString(), frozen.reachedTarget(target, true))
                val lockdown = PrivacyEnforcementCoordinator.acquireLockdown(context, setOf(control))
                assertTrue(lockdown.failed.toString(), lockdown.failed.isEmpty())
                assertTrue(prefs.edit().putStringSet(FirewallSettings.KEY_SELECTED_APPS, setOf(target, control)).commit())
                val manual = FirewallUtils.toggleResult(context, prefs, true)
                assertTrue(manual.diagnosticSummary(), manual.success)

                // Exercise the actual registered receiver. Both notifications must wait for the
                // same operation lock; neither may issue a standalone UID allow on its own.
                val actions = listOf(target to NotificationActionReceiver.ACTION_ALLOW_AND_UNSELECT,
                    control to NotificationActionReceiver.ACTION_WHITELIST_APP)
                for ((key, action) in actions) {
                    FirewallUtils.stateLock.withLock {
                        context.sendBroadcast(Intent(context, NotificationActionReceiver::class.java)
                            .setAction(action).putExtra(NotificationActionReceiver.EXTRA_PACKAGE_NAME, key))
                        waitFor("Notification is accepted by the canonical queue") { FirewallOperations.state.value.busy }
                        assertTrue("Selection is unchanged while the operation lock is held",
                            key in prefs.getStringSet(FirewallSettings.KEY_SELECTED_APPS, emptySet()).orEmpty())
                    }
                    waitFor("Notification releases the manual selection") {
                        !FirewallOperations.state.value.busy &&
                            key !in prefs.getStringSet(FirewallSettings.KEY_SELECTED_APPS, emptySet()).orEmpty()
                    }
                }
                assertTrue(ManualFirewallState.requestedKeys(prefs).intersect(setOf(target, control)).isEmpty())
                assertTrue(ManualFirewallState.pendingAllows(prefs).isEmpty())
                assertTrue("Automatic ownership survives the notification", target in FreezeFirewall.owners(context))
                assertEquals(setOf(control), PrivacyEnforcementCoordinator.lockdownKeys(context))
                assertEquals("Automatic deny survives manual allow", 2, PerUidFirewall.readRule(context, targetUid, 9))
                assertEquals("Lockdown deny survives manual allow", 2, PerUidFirewall.readRule(context, controlUid, 9))

                AppManager.changeFrozen(listOf(target), false, mode = HailData.MODE_SHIZUKU_DISABLE)
                PrivacyEnforcementCoordinator.releaseLockdown(context, setOf(control))
                assertEquals("The released manual owner is not reacquired", 0, PerUidFirewall.readRule(context, targetUid, 9))
                assertEquals(0, PerUidFirewall.readRule(context, controlUid, 9))
            } finally {
                PrivacyEnforcementCoordinator.releaseLockdown(context, setOf(control))
                AppManager.changeFrozen(listOf(target), false, mode = HailData.MODE_SHIZUKU_DISABLE)
            }
        }
    }

    @Test fun confirmedAbsentTargetIsSkippedWithoutClaimingProtectionOrLosingSelection() = runBlocking {
        fixtureSession {
            val missing = "com.aistra.hail.testfixture.missing"
            val helper = requireNotNull(ShizukuUserServiceManager.obtain(context))
            assertEquals("The real privileged lookup must affirm exact-user absence",
                "Error: PACKAGE_NOT_INSTALLED [PACKAGE_NOT_INSTALLED]",
                helper.resolvePackageUid(HPackages.myUserId, missing))
            val selected = setOf(target, missing)
            prefs.edit().putStringSet(FirewallSettings.KEY_SELECTED_APPS, selected).commit()
            val receipt = FirewallUtils.toggleResult(context, prefs, true)
            assertTrue("The installed app is actually denied", PerUidFirewall.readRule(context, targetUid, 9) == 2)
            assertTrue(receipt.diagnosticSummary(), receipt.success && receipt.errors.isEmpty())
            assertEquals("Confirmed absence is explicit in the operation receipt", setOf(missing), receipt.skippedNotInstalled)
            assertEquals("Keep the complete user selection for a later reinstall", selected,
                prefs.getStringSet(FirewallSettings.KEY_SELECTED_APPS, emptySet()))
            assertEquals("Only installed eligible targets remain active requests", setOf(target), ManualFirewallState.requestedKeys(prefs))
            assertTrue(ManualFirewallState.intent(prefs))
            assertTrue(ManualFirewallState.pendingBlocks(prefs).isEmpty())
            assertTrue(ManualFirewallState.pendingAllows(prefs).isEmpty())
            assertFalse("An absent unowned app must not keep retry debt", missing in ManualFirewallState.retryableKeys(prefs))
            assertEquals(setOf(target), ManualFirewallState.verifiedKeys(prefs))
            assertEquals(FirewallProtectionState.PROTECTED, ManualFirewallState.protection(prefs))
            assertFalse("Skipped absence never becomes a Home protection badge", missing in FreezeFirewall.activeKeys(context))
            assertEquals(1, receipt.requestedCount)
            assertEquals(1, receipt.verifiedCount)
            assertEquals(0, receipt.pendingCount)
            assertEquals(FirewallProtectionState.PROTECTED, receipt.protection)
            assertTrue(receipt.diagnosticSummary().startsWith("Hail firewall diagnostic v2\n"))
            assertTrue(receipt.diagnosticSummary().contains("Absent unowned app targets skipped: 1"))
            assertFalse("The summary exposes counts rather than package identities", receipt.diagnosticSummary().contains(missing))

            // An independent automatic rule keeps the chain active. Stopping the
            // remaining manual request restores its journaled rule, preserves the
            // automatic owner's live deny and never revives the retired absent request.
            AppManager.changeFrozen(listOf(control), true, mode = HailData.MODE_SHIZUKU_DISABLE)
            try {
                assertTrue(control in FreezeFirewall.owners(context))
                assertEquals(2, PerUidFirewall.readRule(context, controlUid, 9))
                val stopped = FirewallUtils.toggleResult(context, prefs, false)
                assertTrue(stopped.diagnosticSummary(), stopped.success && stopped.errors.isEmpty())
                assertFalse(ManualFirewallState.intent(prefs))
                assertFalse(FirewallUtils.loadFirewallEnabled(prefs))
                assertTrue(ManualFirewallState.pendingAllows(prefs).isEmpty())
                assertTrue(ManualFirewallState.requestedKeys(prefs).isEmpty())
                assertEquals(0, PerUidFirewall.readRule(context, targetUid, 9))
                assertEquals(2, PerUidFirewall.readRule(context, controlUid, 9))
                assertTrue(control in FreezeFirewall.owners(context))
            } finally {
                AppManager.changeFrozen(listOf(control), false, mode = HailData.MODE_SHIZUKU_DISABLE)
                FreezeFirewall.disableExplicitly(context, control)
            }
        }
    }

    @Test fun confirmedAbsentSelectionCannotReportProtectionWithoutInstalledTargets() = runBlocking {
        fixtureSession {
            val missing = "com.aistra.hail.testfixture.missing"
            val helper = requireNotNull(ShizukuUserServiceManager.obtain(context))
            assertEquals("Error: PACKAGE_NOT_INSTALLED [PACKAGE_NOT_INSTALLED]",
                helper.resolvePackageUid(HPackages.myUserId, missing))
            prefs.edit().putStringSet(FirewallSettings.KEY_SELECTED_APPS, setOf(missing)).commit()
            val receipt = FirewallUtils.toggleResult(context, prefs, true)
            assertFalse("Skipping every target must not manufacture protected state", receipt.success)
            assertTrue(receipt.diagnosticSummary(), receipt.errors.values.any { "[NO_TARGETS]" in it })
            assertEquals(setOf(missing), receipt.skippedNotInstalled)
            assertEquals(setOf(missing), prefs.getStringSet(FirewallSettings.KEY_SELECTED_APPS, emptySet()))
            assertTrue(ManualFirewallState.requestedKeys(prefs).isEmpty())
            assertTrue(ManualFirewallState.verifiedKeys(prefs).isEmpty())
            assertTrue(ManualFirewallState.pendingBlocks(prefs).isEmpty())
            assertTrue(ManualFirewallState.retryableKeys(prefs).isEmpty())
            assertEquals(0, receipt.requestedCount)
            assertEquals(0, receipt.verifiedCount)
            assertEquals(0, receipt.pendingCount)
            assertEquals(FirewallProtectionState.FAILED, receipt.protection)
            assertEquals(FirewallProtectionState.FAILED, ManualFirewallState.protection(prefs))
            assertFalse(receipt.manualEnabled)
            assertFalse(FirewallUtils.loadFirewallEnabled(prefs))
            assertTrue("Failed activation preserves the user's requested intent", ManualFirewallState.intent(prefs))
            assertFalse(missing in FreezeFirewall.activeKeys(context))
            assertEquals(0, PerUidFirewall.readRule(context, targetUid, 9))
            assertEquals(0, PerUidFirewall.readRule(context, controlUid, 9))

            val added = FirewallUtils.deltaResult(context, prefs, listOf(target), block = true, syncSelection = true)
            assertTrue(added.diagnosticSummary(), added.success && added.errors.isEmpty())
            assertTrue(added.skippedNotInstalled.isEmpty())
            assertEquals(setOf(missing, target), prefs.getStringSet(FirewallSettings.KEY_SELECTED_APPS, emptySet()))
            assertEquals(setOf(target), ManualFirewallState.requestedKeys(prefs))
            assertEquals(setOf(target), ManualFirewallState.verifiedKeys(prefs))
            assertEquals(1, added.requestedCount)
            assertEquals(1, added.verifiedCount)
            assertEquals(0, added.pendingCount)
            assertEquals("Verified target recovery clears the obsolete no-target failure", 0,
                added.pendingDiagnostics.outstandingFailures)
            assertEquals(FirewallProtectionState.PROTECTED, added.protection)
            assertEquals(FirewallProtectionState.PROTECTED, ManualFirewallState.protection(prefs))
            assertTrue(added.manualEnabled)
            assertTrue(FirewallUtils.loadFirewallEnabled(prefs))
            assertFalse(missing in FreezeFirewall.activeKeys(context))
            assertEquals(2, PerUidFirewall.readRule(context, targetUid, 9))
            assertEquals(0, PerUidFirewall.readRule(context, controlUid, 9))
        }
    }

    @Test fun partialActivationPreservesSelectionAndPendingRequests() = runBlocking {
        fixtureSession {
            prefs.edit().putStringSet(FirewallSettings.KEY_SELECTED_APPS, setOf(target)).commit()
            val enabled = FirewallUtils.toggleResult(context, prefs, true)
            assertTrue(enabled.diagnosticSummary(), enabled.success && enabled.errors.isEmpty())
            val helper = requireNotNull(ShizukuUserServiceManager.obtain(context))
            assertEquals("The additional target really is installed", controlUid,
                requireNotNull(PerUidFirewall.resolveUidChecked(context, control)))
            val selected = setOf(target, control)
            try {
                // Exercise a real unavailable backend, not a fabricated absence reply.
                // The existing authorized helper supplies independent read-only kernel
                // observations while the configured LADB backend is disconnected.
                prefs.edit().putString(FirewallSettings.KEY_WORKING_MODE, WorkingMode.LADB.name).commit()
                assertFalse(FirewallUtils.checkBackendReady(context, false))
                val receipt = FirewallUtils.deltaResult(context, prefs, listOf(control), block = true, syncSelection = true)
                assertFalse("An unavailable target cannot be reported as fully protected", receipt.success)
                assertTrue(receipt.diagnosticSummary(), receipt.errors.values.any { "[BACKEND_NOT_READY]" in it })
                assertTrue("Backend failure is not evidence of uninstall", receipt.skippedNotInstalled.isEmpty())
                assertEquals(selected, prefs.getStringSet(FirewallSettings.KEY_SELECTED_APPS, emptySet()))
                assertEquals(selected, ManualFirewallState.requestedKeys(prefs))
                assertTrue(ManualFirewallState.intent(prefs))
                assertEquals(setOf(control), ManualFirewallState.pendingBlocks(prefs))
                assertTrue(ManualFirewallState.pendingAllows(prefs).isEmpty())
                assertTrue("Transient failure retains bounded-retry eligibility", control in ManualFirewallState.retryableKeys(prefs))
                assertEquals(setOf(target), ManualFirewallState.verifiedKeys(prefs))
                assertEquals(FirewallProtectionState.PARTIAL, ManualFirewallState.protection(prefs))
                assertFalse("Unverified intent never becomes a Home protection badge", control in FreezeFirewall.activeKeys(context))
                assertEquals(2, receipt.requestedCount)
                assertEquals(1, receipt.verifiedCount)
                assertEquals(1, receipt.pendingCount)
                assertEquals(FirewallProtectionState.PARTIAL, receipt.protection)
                assertEquals("The previously verified live deny is preserved", "2", helper.getUidFirewallRule(9, targetUid))
                assertEquals("An unavailable request must not claim an unapplied deny", "0", helper.getUidFirewallRule(9, controlUid))

                prefs.edit().putString(FirewallSettings.KEY_WORKING_MODE, WorkingMode.SHIZUKU.name).commit()
                assertTrue(FirewallUtils.checkBackendReady(context, false))
                val recovered = FirewallUtils.reconcileResult(context, prefs)
                assertTrue(recovered.diagnosticSummary(), recovered.success && recovered.errors.isEmpty())
                assertTrue(recovered.skippedNotInstalled.isEmpty())
                assertEquals(selected, ManualFirewallState.requestedKeys(prefs))
                assertEquals(selected, ManualFirewallState.verifiedKeys(prefs))
                assertFalse(ManualFirewallState.hasPending(prefs))
                assertFalse(control in ManualFirewallState.retryableKeys(prefs))
                assertEquals(FirewallProtectionState.PROTECTED, ManualFirewallState.protection(prefs))
                assertEquals(2, recovered.requestedCount)
                assertEquals(2, recovered.verifiedCount)
                assertEquals(0, recovered.pendingCount)
                assertEquals(2, PerUidFirewall.readRule(context, targetUid, 9))
                assertEquals(2, PerUidFirewall.readRule(context, controlUid, 9))
            } finally {
                prefs.edit().putString(FirewallSettings.KEY_WORKING_MODE, WorkingMode.SHIZUKU.name).commit()
            }
        }
    }

    @Test fun reconciliationCompletesPendingChangesAndPreservesOtherRules() = runBlocking {
        fixtureSession {
            prefs.edit().putStringSet(FirewallSettings.KEY_SELECTED_APPS, setOf(target, control)).commit()
            val enabled = FirewallUtils.toggleResult(context, prefs, true)
            assertTrue(enabled.diagnosticSummary(), enabled.success && enabled.errors.isEmpty())
            // Simulate losing the completion record after a real, journal-owned kernel write.
            // Only persistence is staged; reconciliation below uses the live Shizuku backend.
            FirewallUtils.stateLock.withLock {
                ManualFirewallState.recordRequest(prefs, setOf(target), emptySet(), intent = true)
                ManualFirewallState.recordResults(prefs, setOf(target), emptySet(), emptySet(), emptySet(),
                    retryable = setOf(target))
                assertEquals(setOf(target), ManualFirewallState.pendingBlocks(prefs))
                assertEquals(setOf(control), ManualFirewallState.verifiedKeys(prefs))
                assertTrue(ManualFirewallState.intent(prefs))
            }
            val blockRetry = FirewallUtils.reconcileResult(context, prefs)
            assertTrue(blockRetry.diagnosticSummary(), blockRetry.success && blockRetry.errors.isEmpty())
            assertEquals(2, PerUidFirewall.readRule(context, targetUid, 9))
            assertEquals("Retrying one UID preserves another verified deny", 2,
                PerUidFirewall.readRule(context, controlUid, 9))
            assertEquals(setOf(target, control), ManualFirewallState.verifiedKeys(prefs))
            assertFalse(ManualFirewallState.hasPending(prefs))

            FirewallUtils.stateLock.withLock {
                prefs.edit().putStringSet(FirewallSettings.KEY_SELECTED_APPS, setOf(target)).commit()
                ManualFirewallState.recordRequest(prefs, emptySet(), setOf(control))
                ManualFirewallState.recordResults(prefs, emptySet(), setOf(control), emptySet(), emptySet(),
                    retryable = setOf(control))
                assertEquals(setOf(control), ManualFirewallState.pendingAllows(prefs))
                assertTrue(ManualFirewallState.pendingBlocks(prefs).isEmpty())
                assertEquals(setOf(target), ManualFirewallState.verifiedKeys(prefs))
            }
            val allowRetry = FirewallUtils.reconcileResult(context, prefs)
            assertTrue(allowRetry.diagnosticSummary(), allowRetry.success && allowRetry.errors.isEmpty())
            assertEquals(0, PerUidFirewall.readRule(context, controlUid, 9))
            assertEquals(2, PerUidFirewall.readRule(context, targetUid, 9))
            assertEquals(setOf(target), ManualFirewallState.requestedKeys(prefs))
            assertEquals(setOf(target), ManualFirewallState.verifiedKeys(prefs))
            assertFalse(ManualFirewallState.hasPending(prefs))
        }
    }

    @Test fun automaticReconcileInvalidatesExternallyClearedRule() = runBlocking {
        fixtureSession {
            try {
                AppManager.changeFrozen(listOf(target), true, mode = HailData.MODE_SHIZUKU_DISABLE)
                assertTrue(target in FreezeFirewall.owners(context))
                assertTrue(target in FreezeFirewall.activeKeys(context))
                assertEquals(2, PerUidFirewall.readRule(context, targetUid, 9))
                // A second writer changes the live rule after Hail cached successful verification.
                shell("cmd connectivity set-package-networking-enabled true $target")
                assertEquals(0, PerUidFirewall.readRule(context, targetUid, 9))
                val receipt = FreezeFirewall.reconcile(context, setOf(target), emptySet())
                assertEquals(0, receipt.verified)
                assertEquals(1, receipt.pending)
                assertTrue("Foreign drift is reported as an ownership conflict", "UID_RULE_CONFLICT" in receipt.categories)
                assertTrue("Ownership remains available for safe restoration", target in FreezeFirewall.owners(context))
                assertFalse("An old verified badge cannot survive failed live readback", target in FreezeFirewall.activeKeys(context))
                assertEquals("Reconciliation does not overwrite another writer", 0, PerUidFirewall.readRule(context, targetUid, 9))
                assertTrue("A permanent ownership conflict is not automatically retried", receipt.retryable.isEmpty())
            } finally {
                AppManager.changeFrozen(listOf(target), false, mode = HailData.MODE_SHIZUKU_DISABLE)
                FreezeFirewall.disableExplicitly(context, target)
            }
        }
    }

    @Test fun automaticReconcileRepairsDisabledChainWithoutReplayingUidWrites() = runBlocking {
        // Changing the shared chain directly is restricted to the disposable CI emulator.
        assumeTrue(InstrumentationRegistry.getArguments().getString("hailCiFixtures") == "true")
        fixtureSession {
            try {
                AppManager.changeFrozen(listOf(target), true, mode = HailData.MODE_SHIZUKU_DISABLE)
                assertTrue(target in FreezeFirewall.owners(context))
                assertEquals(2, PerUidFirewall.readRule(context, targetUid, 9))
                val helper = requireNotNull(ShizukuUserServiceManager.obtain(context))
                fun writes(): Long = Regex("(?:^|\\s)writes=([0-9]+)(?=\\s|$)")
                    .find(helper.firewallVerificationMetrics)?.groupValues?.get(1)?.toLong()
                    ?: error("The current helper must expose verification counters")
                val before = FirewallUtils.stateLock.withLock {
                    shell("cmd connectivity set-chain3-enabled false")
                    assertEquals(false, PerUidFirewall.chainEnabled(context))
                    writes()
                }
                val receipt = FreezeFirewall.reconcile(context, setOf(target), emptySet())
                assertTrue(receipt.errors.toString(), receipt.errors.isEmpty())
                assertEquals(1, receipt.verified)
                assertEquals(0, receipt.pending)
                // Package broadcasts can start another verification immediately after this
                // receipt. Observe its completed transaction, not temporary evidence invalidation.
                FirewallUtils.stateLock.withLock {
                    assertEquals(true, PerUidFirewall.chainEnabled(context))
                    assertEquals(2, PerUidFirewall.readRule(context, targetUid, 9))
                    assertTrue("Fresh automatic evidence survives completed background work",
                        target in FreezeFirewall.activeKeys(context))
                    assertEquals("Only the chain is written; unchanged UID rules are read back", before + 1, writes())
                }
            } finally {
                AppManager.changeFrozen(listOf(target), false, mode = HailData.MODE_SHIZUKU_DISABLE)
                FreezeFirewall.disableExplicitly(context, target)
            }
        }
    }

    @Test fun automaticReconcileUnknownStateDoesNotAcquireAndHonorsExplicitRelease() = runBlocking {
        fixtureSession {
            try {
                AppManager.changeFrozen(listOf(target), true, mode = HailData.MODE_SHIZUKU_DISABLE)
                assertTrue(target in FreezeFirewall.activeKeys(context))
                // The automatic owner predates an overlapping manual request for this exact key.
                prefs.edit().putStringSet(FirewallSettings.KEY_SELECTED_APPS, setOf(target)).commit()
                val manual = FirewallUtils.toggleResult(context, prefs, true)
                assertTrue(manual.diagnosticSummary(), manual.success && manual.errors.isEmpty())
                assertTrue(target in ManualFirewallState.verifiedKeys(prefs))
                val helper = requireNotNull(ShizukuUserServiceManager.obtain(context))
                fun writes(): Long = Regex("(?:^|\\s)writes=([0-9]+)(?=\\s|$)")
                    .find(helper.firewallVerificationMetrics)?.groupValues?.get(1)?.toLong()
                    ?: error("The current helper must expose verification counters")
                // Model an earlier acquisition queued before its package state became unreadable.
                FirewallUtils.stateLock.withLock {
                    assertTrue(prefs.edit().putStringSet("freeze_firewall_pending", setOf(control)).commit())
                }
                val unknown = FreezeFirewall.reconcile(context, emptySet(), emptySet(), setOf(target, control))
                assertEquals(0, unknown.verified)
                assertEquals(2, unknown.pending)
                assertTrue("PACKAGE_STATE_UNAVAILABLE" in unknown.categories)
                assertFalse(target in FreezeFirewall.activeKeys(context))
                assertFalse(target in ManualFirewallState.verifiedKeys(prefs))
                assertTrue(target in ManualFirewallState.pendingBlocks(prefs))
                assertFalse(control in FreezeFirewall.owners(context))
                assertEquals("Unknown metadata never grants permission for a new deny", 0, PerUidFirewall.readRule(context, controlUid, 9))
                val before = writes()
                val recovered = FreezeFirewall.reconcile(context, setOf(target), emptySet())
                assertTrue(recovered.errors.toString(), recovered.errors.isEmpty())
                assertEquals(1, recovered.verified)
                assertTrue(target in FreezeFirewall.activeKeys(context))
                assertTrue(target in ManualFirewallState.verifiedKeys(prefs))
                assertFalse(target in ManualFirewallState.pendingBlocks(prefs))
                assertEquals(FirewallProtectionState.PROTECTED, ManualFirewallState.protection(prefs))
                assertEquals("Fresh shared evidence completes manual policy without replaying UID rules", before, writes())
                // Model process death after the explicit release intent was durably written.
                FirewallUtils.stateLock.withLock {
                    assertTrue(prefs.edit().putStringSet("freeze_firewall_pending_releases_v2", setOf(target)).commit())
                    ManualFirewallState.recordRequest(prefs, emptySet(), setOf(target))
                }
                val released = FreezeFirewall.reconcile(context, emptySet(), emptySet(), setOf(target))
                assertTrue(released.errors.toString(), released.errors.isEmpty())
                assertEquals(1, released.released)
                assertEquals(0, released.pending)
                assertFalse(target in FreezeFirewall.tracked(context))
                assertEquals("The explicit release wins despite uncertain package metadata", 0, PerUidFirewall.readRule(context, targetUid, 9))
            } finally {
                FreezeFirewall.disableExplicitly(context, control)
                AppManager.changeFrozen(listOf(target), false, mode = HailData.MODE_SHIZUKU_DISABLE)
                FreezeFirewall.disableExplicitly(context, target)
            }
        }
    }

    @Test fun focusTrackerWritesUpdateManualVerificationLedger() = runBlocking {
        fixtureSession {
            prefs.edit().putString(FirewallSettings.KEY_FIREWALL_MODE, FirewallMode.FOCUS_TRACKER.name)
                .putStringSet(FirewallSettings.KEY_SELECTED_APPS, setOf(target)).commit()
            // Focus Tracker has no initial deny set. Its first service-driven deny must
            // enter the manual ledger rather than updating only the legacy active set.
            launch(control, hostTraffic = false)
            val enabled = FirewallUtils.toggleResult(context, prefs, true)
            assertTrue(enabled.diagnosticSummary(), enabled.success && enabled.errors.isEmpty())
            waitFor("A dynamic deny is recorded and shown as verified") {
                PerUidFirewall.readRule(context, targetUid, 9) == 2 &&
                    target in ManualFirewallState.requestedKeys(prefs) &&
                    target in ManualFirewallState.verifiedKeys(prefs) &&
                    target in FreezeFirewall.activeKeys(context)
            }
            assertTrue(ManualFirewallState.pendingBlocks(prefs).isEmpty())
            openHail()
            waitFor("A live Focus Tracker exemption removes the active deny badge") {
                PerUidFirewall.readRule(context, targetUid, 9) == 0 && target !in FreezeFirewall.activeKeys(context)
            }
            launch(control, hostTraffic = false)
            waitFor("Leaving Hail restores both the real deny and manual verification") {
                PerUidFirewall.readRule(context, targetUid, 9) == 2 &&
                    target in ManualFirewallState.verifiedKeys(prefs) && target in FreezeFirewall.activeKeys(context)
            }
            assertRuleResults(PerUidFirewall.verifyOwnedRules(context, listOf(target)))
            assertTrue(ManualFirewallState.pendingBlocks(prefs).isEmpty())
            assertTrue(ManualFirewallState.pendingAllows(prefs).isEmpty())
            assertTrue(ManualFirewallState.intent(prefs))
            assertEquals(setOf(target), prefs.getStringSet(FirewallSettings.KEY_SELECTED_APPS, emptySet()))
            val notification = awaitControlNotification(4002)
            assertNotNull("Successful Focus Tracker updates retain the settings click target", notification.contentIntent)
            val stop = notification.actions.orEmpty().single {
                it.title.toString() == context.getString(com.aistra.hail.firewall.R.string.hail_fw_control_disable_action)
            }
            stop.actionIntent.send()
            waitFor("The Focus Tracker notification action stops its manual policy and watcher") {
                !ManualFirewallState.intent(prefs) && !FirewallUtils.loadFirewallEnabled(prefs) &&
                    !ForegroundTaskWatcher.isActive && PerUidFirewall.readRule(context, targetUid, 9) == 0
            }
        }
    }

    @Test fun manualControlsSurviveCallerCancellationAndSerializeRapidTaps() = runBlocking {
        fixtureSession {
            prefs.edit().putStringSet(FirewallSettings.KEY_SELECTED_APPS, setOf(target)).commit()
            val enabled = FirewallUtils.toggleResult(context, prefs, true)
            assertTrue(enabled.diagnosticSummary(), enabled.success && enabled.errors.isEmpty())
            lateinit var accepted: Deferred<FirewallOperationReceipt>
            FirewallUtils.stateLock.withLock {
                // A stale verified-enable marker must not decide the direction of a user tap.
                prefs.edit().putBoolean(FirewallSettings.KEY_FIREWALL_ENABLED, false)
                    .remove(FirewallSettings.KEY_FIREWALL_SAVED_ELAPSED).commit()
                ManualFirewallState.recordIntent(prefs, true)
                accepted = FirewallOperations.control(context, FirewallControlTrace.Source.QUICK_SETTINGS)
                assertFalse("The OFF request is durable before the busy rule lock becomes available",
                    ManualFirewallState.intent(prefs))
                val observer = launch(start = CoroutineStart.UNDISPATCHED) { accepted.await() }
                observer.cancel() // The tile service may disappear while its accepted action is waiting.
                waitFor("The accepted control reaches the shared operation lock") {
                    val trace = FirewallControlTrace.snapshot(prefs)
                    (0 until trace.length()).any { trace.getJSONObject(it).optString("phase") == "STARTED" }
                }
                assertTrue(accepted.isActive)
                // An older operation may finish writing its raw intent after admission.
                // The newer accepted OFF must continue to override that stale write.
                ManualFirewallState.recordIntent(prefs, true)
                assertFalse(ManualFirewallState.intent(prefs))
            }
            val stopped = accepted.await()
            assertTrue(stopped.diagnosticSummary(), stopped.success && stopped.errors.isEmpty())
            assertFalse(stopped.manualIntent)
            assertEquals(0, PerUidFirewall.readRule(context, targetUid, 9))
            val first = FirewallOperations.control(context, FirewallControlTrace.Source.QUICK_SETTINGS)
            assertTrue(ManualFirewallState.intent(prefs))
            val second = FirewallOperations.control(context, FirewallControlTrace.Source.QUICK_SETTINGS)
            assertFalse(ManualFirewallState.intent(prefs))
            assertEquals(FirewallOperationKind.ENABLE, first.await().operation)
            assertEquals(FirewallOperationKind.DISABLE, second.await().operation)
            assertFalse(ManualFirewallState.intent(prefs))
            assertFalse(FirewallUtils.loadFirewallEnabled(prefs))
            assertEquals(0, PerUidFirewall.readRule(context, targetUid, 9))
            val trace = FirewallControlTrace.snapshot(prefs)
            assertEquals(3, (0 until trace.length()).count {
                trace.getJSONObject(it).optString("phase") == "COMPLETED" &&
                    trace.getJSONObject(it).optString("source") == "QUICK_SETTINGS"
            })
        }
    }

    @Test fun notificationControlsPreserveAutomaticProtectionAndStopForegroundWatcher() = runBlocking {
        fixtureSession {
            try {
                val frozen = AppManager.changeFrozen(listOf(control), true, mode = HailData.MODE_SHIZUKU_DISABLE)
                assertTrue(frozen.toString(), frozen.reachedTarget(control, true) && frozen.firewallFailures.isEmpty())
                prefs.edit().putString(FirewallSettings.KEY_FIREWALL_MODE, FirewallMode.SMART_FOREGROUND.name)
                    .putStringSet(FirewallSettings.KEY_SELECTED_APPS, setOf(target)).commit()
                val enabled = FirewallUtils.toggleResult(context, prefs, true)
                assertTrue(enabled.diagnosticSummary(), enabled.success && enabled.errors.isEmpty())
                waitFor("The manual foreground watcher is running") { ForegroundTaskWatcher.isActive }
                val manager = context.getSystemService(NotificationManager::class.java)
                val notification = awaitControlNotification(4002)
                assertNotNull(notification.contentIntent)
                val stop = notification.actions.orEmpty().single {
                    it.title.toString() == context.getString(com.aistra.hail.firewall.R.string.hail_fw_control_disable_action)
                }
                stop.actionIntent.send()
                waitFor("Notification stop releases manual rules and stops the watcher") {
                    !ManualFirewallState.intent(prefs) && !FirewallUtils.loadFirewallEnabled(prefs) &&
                        !ForegroundTaskWatcher.isActive && PerUidFirewall.readRule(context, targetUid, 9) == 0
                }
                assertTrue(control in FreezeFirewall.owners(context))
                assertEquals("Automatic freeze ownership survives a manual stop", 2,
                    PerUidFirewall.readRule(context, controlUid, 9))
                val before = FirewallControlTrace.snapshot(prefs).let { saved ->
                    (0 until saved.length()).maxOf { saved.getJSONObject(it).getLong("requestId") }
                }
                stop.actionIntent.send() // A stale explicit OFF button must remain OFF, never invert.
                waitFor("The stale notification action completes through the same dispatcher") {
                    val saved = FirewallControlTrace.snapshot(prefs)
                    (0 until saved.length()).any {
                        saved.getJSONObject(it).getLong("requestId") > before &&
                            saved.getJSONObject(it).getString("phase") == "COMPLETED"
                    }
                }
                assertFalse(ManualFirewallState.intent(prefs))
                assertEquals(2, PerUidFirewall.readRule(context, controlUid, 9))

                prefs.edit().putString(FirewallSettings.KEY_FIREWALL_MODE, FirewallMode.SCREEN_LOCK_MODE.name).commit()
                assertTrue(FirewallUtils.toggleResult(context, prefs, true).success)
                awaitControlNotification(4003)
                FirewallUtils.stateLock.withLock {
                    ManualFirewallState.recordIntent(prefs, false)
                    assertTrue("Cleanup has not yet cleared the legacy enable marker", FirewallUtils.loadFirewallEnabled(prefs))
                }
                waitFor("A stop intent ends screen-lock monitoring before cleanup finishes") {
                    manager.activeNotifications.none { it.id == 4003 }
                }
                ScreenLockMonitorService.sync(context)
                assertFalse(ManualFirewallState.intent(prefs))
                assertTrue(FirewallOperations.control(context, FirewallControlTrace.Source.NOTIFICATION, false).await().success)
                assertEquals(2, PerUidFirewall.readRule(context, controlUid, 9))
            } finally {
                AppManager.changeFrozen(listOf(control), false, mode = HailData.MODE_SHIZUKU_DISABLE)
                FreezeFirewall.disableExplicitly(context, control)
            }
        }
    }

    @Test fun foregroundWatcherRestartsAfterItsStreamStops() = runBlocking {
        fixtureSession {
            prefs.edit().putString(FirewallSettings.KEY_FIREWALL_MODE, FirewallMode.SMART_FOREGROUND.name)
                .putStringSet(FirewallSettings.KEY_SELECTED_APPS, setOf(target)).commit()
            val enabled = FirewallUtils.toggleResult(context, prefs, true)
            assertTrue(enabled.diagnosticSummary(), enabled.success && enabled.errors.isEmpty())
            waitFor("A real foreground stream is connected") { ForegroundTaskWatcher.isActive }
            val restarts = ForegroundTaskWatcher.restartCount
            ForegroundTaskWatcher.stop()
            waitFor("The service replaces the stopped stream", 20_000) {
                ForegroundTaskWatcher.isActive && ForegroundTaskWatcher.restartCount > restarts
            }
            assertEquals("A background app remains blocked during recovery", 2,
                PerUidFirewall.readRule(context, targetUid, 9))
            launch(target, hostTraffic = false)
            waitFor("The replacement stream observes the actual visible app") {
                PerUidFirewall.readRule(context, targetUid, 9) == 0
            }
            device.pressHome()
            waitFor("Leaving the app restores the deny after stream recovery") {
                PerUidFirewall.readRule(context, targetUid, 9) == 2
            }
            assertTrue(ManualFirewallState.intent(prefs))
            assertEquals(setOf(target), prefs.getStringSet(FirewallSettings.KEY_SELECTED_APPS, emptySet()))
        }
    }

    @Test fun networkProbeRequiresControlsForTcpUdpAndExistingConnections() = runBlocking {
        // 10.0.2.2 is emulator-only. Physical IPv4/IPv6 and transport claims need their own reachable endpoint.
        assumeTrue(InstrumentationRegistry.getArguments().getString("hailCiFixtures") == "true")
        fixtureSession {
            val counters = listOf("firewall-acks.txt", "firewall-udp-acks.txt", "firewall-existing-tcp-acks.txt")
            launch(control)
            launch(target)
            openHail()
            val baselineReady = kotlinx.coroutines.withTimeoutOrNull(12_000L) {
                while (!counters.all { counter(target, it) >= 3 && counter(control, it) >= 3 }) delay(100)
                true
            } == true
            assumeTrue("INCONCLUSIVE: protocol baseline or independent endpoint unavailable", baselineReady)
            val persistentAcks = counter(target, "firewall-existing-tcp-acks.txt")
            val connections = counter(target, "firewall-existing-tcp-connections.txt")
            assertTrue("Baseline includes messages over an existing connection", persistentAcks > connections)
            assertTrue(PerUidFirewall.lastError, PerUidFirewall.setChainEnabled(context, true))
            assertRuleResults(PerUidFirewall.setRules(context, listOf(target to PerUidFirewall.RULE_DENY)))
            waitFor("Android confirms target deny") { PerUidFirewall.readRule(context, targetUid, 9) == 2 }
            delay(900)
            val denied = counters.associateWith { counter(target, it) }
            val controls = counters.associateWith { counter(control, it) }
            delay(1800)
            assumeTrue("INCONCLUSIVE: independent connectivity changed during the denied trial",
                counters.all { counter(control, it) > controls.getValue(it) })
            counters.forEach {
                assertEquals("Denied protocol $it", denied.getValue(it), counter(target, it))
                assertTrue("Live independent control for $it", counter(control, it) > controls.getValue(it))
            }
            assertTrue(PerUidFirewall.lastError, PerUidFirewall.setChainEnabled(context, false))
            waitFor("Every tested protocol must recover after unblock") {
                counters.all { counter(target, it) >= denied.getValue(it) + 3 }
            }
        }
    }

    @Test fun firewallBlocksTrafficWithoutFreezingAndExpiresTemporaryAccess() = runBlocking {
        fixtureSession {
            launch(control)
            launch(target)
            openHail()
            waitFor("Both live apps communicate with the host") { count(target) >= 3 && count(control) >= 3 }
            assertTrue(PerUidFirewall.lastError, PerUidFirewall.setChainEnabled(context, true))
            assertRuleResults(PerUidFirewall.setRules(context, listOf(target to PerUidFirewall.RULE_DENY)))
            waitFor("Target rule is observed in Android") { PerUidFirewall.readRule(context, targetUid, 9) == 2 }
            assertBlockedWhileRunning(target)

            val stale = PerUidFirewall.setForegroundRules(context,
                listOf(target to PerUidFirewall.RULE_DEFAULT), expectedForeground = target)
            assertTrue("A stale foreground candidate must not open networking", stale.none { it.success })
            assertEquals(2, PerUidFirewall.readRule(context, targetUid, 9))
            val beforeAllowed = count(target)
            launch(target)
            assertRuleResults(PerUidFirewall.setForegroundRules(context, listOf(target to PerUidFirewall.RULE_DEFAULT)))
            waitFor("A temporary exemption restores host traffic") { count(target) >= beforeAllowed + 3 }
            device.pressHome()
            // No renewal is sent. A failed/dead app-side monitor must not grant permanent access.
            waitFor("Privileged lease expires back to deny", 18_000) {
                PerUidFirewall.readRule(context, targetUid, 9) == 2
            }
            assertBlockedWhileRunning(target)

            // Simulate another firewall writing an unrelated UID after Hail takes ownership.
            shell("cmd connectivity set-package-networking-enabled false $control")
            waitFor("External fixture rule is present") { PerUidFirewall.readRule(context, controlUid, 9) == 2 }
            assertTrue(PerUidFirewall.lastError, PerUidFirewall.setChainEnabled(context, false))
            assertEquals("Hail restores its own target", 0, PerUidFirewall.readRule(context, targetUid, 9))
            assertEquals("Another writer's rule survives Hail cleanup", 2, PerUidFirewall.readRule(context, controlUid, 9))
            assertEquals("A chain still used by another writer stays enabled", true, PerUidFirewall.chainEnabled(context))
            val resumed = count(target)
            waitFor("Own target networking resumes after firewall off") { count(target) >= resumed + 3 }
        }
    }

    @Test fun foregroundAccessFollowsTheVisibleAppAndReblocksOnLock() = runBlocking {
        fixtureSession {
            launch(control)
            launch(target)
            openHail()
            waitFor("Target fixture is communicating") { count(target) >= 3 }
            prefs.edit()
                .putString(FirewallSettings.KEY_FIREWALL_MODE, FirewallMode.SMART_FOREGROUND.name)
                .putStringSet(FirewallSettings.KEY_SELECTED_APPS, setOf(target))
                .commit()
            assertTrue(FirewallUtils.operationErrors().toString(), FirewallUtils.toggle(context, prefs, true))
            waitFor("A background selected app is blocked") { PerUidFirewall.readRule(context, targetUid, 9) == 2 }
            assertBlockedWhileRunning(target)
            val beforeForeground = count(target)
            val observedDuringControl = java.util.concurrent.atomic.AtomicBoolean(false)
            ForegroundPrivacyEvents.setConsumer(context, true) { key ->
                if (key == target) observedDuringControl.set(true)
            }
            try {
                lateinit var repeatedOn: Deferred<FirewallOperationReceipt>
                FirewallUtils.stateLock.withLock {
                    // Hold only the policy mutation, not foreground observation. The
                    // same target must recover when an unchanged On finishes.
                    repeatedOn = FirewallOperations.toggle(context, true)
                    assertTrue("Repeated On is admitted while the existing policy stays enabled",
                        FirewallOperations.hasPendingControls(context) && ManualFirewallState.intent(prefs))
                    launch(target)
                    waitFor("The service processes the focused target while On is pending") {
                        observedDuringControl.get()
                    }
                    assertTrue(repeatedOn.isActive)
                    assertEquals("A pending control cannot grant temporary networking", 2,
                        PerUidFirewall.readRule(context, targetUid, 9))
                    assertTrue(prefs.getStringSet(ForegroundDetectionService.KEY_TEMPORARY_PACKAGES,
                        emptySet()).orEmpty().isEmpty())
                }
                val reapplied = repeatedOn.await()
                assertTrue(reapplied.diagnosticSummary(), reapplied.success && reapplied.errors.isEmpty())
                assertFalse(FirewallOperations.hasPendingControls(context))
                waitFor("Completing unchanged On resumes access without switching the focused app") {
                    PerUidFirewall.readRule(context, targetUid, 9) == 0 && count(target) >= beforeForeground + 3
                }
                assertTrue("The target remains visible throughout control completion", device.hasObject(By.pkg(target)))
            } finally {
                // Restore the normal app-owned consumer and its saved automation settings.
                com.aistra.hail.privacy.PrivacyRuntime.requestRecovery(context)
            }
            device.pressHome()
            waitFor("Leaving the target reblocks it") { PerUidFirewall.readRule(context, targetUid, 9) == 2 }
            assertBlockedWhileRunning(target)
            launch(target)
            waitFor("Returning to the target allows it again") { PerUidFirewall.readRule(context, targetUid, 9) == 0 }
            device.sleep()
            waitFor("Locking the screen removes the foreground exception") { PerUidFirewall.readRule(context, targetUid, 9) == 2 }
            assertBlockedWhileRunning(target)
            device.wakeUp()
            device.pressMenu()
            openHail()
            assertTrue(FirewallUtils.operationErrors().toString(), FirewallUtils.toggle(context, prefs, false))
            val afterOff = count(target)
            waitFor("Turning the firewall off restores traffic") { count(target) >= afterOff + 3 }
            assertEquals(PackageManager.PERMISSION_GRANTED, pm.checkPermission(Manifest.permission.INTERNET, target))
        }
    }

    @Test fun profileTileCanEnableWithoutLettingAutomationUndoStop() = runBlocking {
        fixtureSession {
            prefs.edit().putBoolean(FirewallSettings.KEY_TILE_COLLAPSE_SHADE, false)
                .putBoolean(FirewallSettings.KEY_AUTO_ENABLE_ON_PROFILE_ACTIVATE, true).commit()
            val profile = ProfilesStore.create(context, "Tile fixture", setOf(target),
                FirewallMode.ADAPTIVE.name, "{}", false)
            assertFalse(ManualFirewallState.intent(prefs))

            // Use the real profile tile activation path and its durable control queue.
            ProfileActivator.activateFromTile(context, profile)
            waitFor("An explicit profile tile action can enable a previously stopped firewall") {
                ManualFirewallState.intent(prefs) && FirewallUtils.loadFirewallEnabled(prefs) &&
                    PerUidFirewall.readRule(context, targetUid, 9) == 2
            }
            assertEquals(profile.id, ProfilesStore.activeProfileId(context))
            val stopped = FirewallOperations.toggle(context, false).await()
            assertTrue(stopped.diagnosticSummary(), stopped.success)
            assertEquals(0, PerUidFirewall.readRule(context, targetUid, 9))

            // Profile loading must stay in the command admitted at the gesture. If it
            // later submits a fresh On after asynchronous loading, it can overtake Off.
            val queuedProfile = ProfilesStore.create(context, "Queued tile fixture", setOf(control),
                FirewallMode.ADAPTIVE.name, "{}", false)
            data class ProfileCompletion(val event: FirewallControlTrace.Event,
                val profileId: String?, val selected: Set<String>)
            val completions = java.util.concurrent.CopyOnWriteArrayList<ProfileCompletion>()
            val previousListener = FirewallControlTrace.listener
            FirewallControlTrace.listener = { event ->
                if (event.phase == FirewallControlTrace.Phase.COMPLETED) {
                    completions.add(ProfileCompletion(event, ProfilesStore.activeProfileId(context),
                        prefs.getStringSet(FirewallSettings.KEY_SELECTED_APPS, emptySet()).orEmpty().toSet()))
                }
                previousListener?.invoke(event)
            }
            try {
                var profileRequestId = 0L
                var stopRequestId = 0L
                lateinit var stopAfterProfile: Deferred<FirewallOperationReceipt>
                FirewallUtils.stateLock.withLock {
                    ProfileActivator.activateFromTile(context, queuedProfile)
                    assertTrue("The profile On is admitted before waiting for the rule lock", ManualFirewallState.intent(prefs))
                    assertTrue(FirewallOperations.hasPendingControls(context))
                    assertEquals(queuedProfile.id, prefs.getString("manual_firewall_control_profile_id_v1", null))
                    val savedProfile = com.aistra.hail.firewall.model.Profile.fromJson(org.json.JSONObject(
                        requireNotNull(prefs.getString("manual_firewall_control_profile_json_v1", null))))
                    assertEquals("The accepted profile snapshot survives pending-command recovery", queuedProfile, savedProfile)
                    assertEquals("Profile selection changes only when its queued operation obtains the lock",
                        profile.id, ProfilesStore.activeProfileId(context))
                    assertEquals(setOf(target), prefs.getStringSet(FirewallSettings.KEY_SELECTED_APPS, emptySet()))
                    profileRequestId = FirewallControlTrace.snapshot(prefs).let { trace ->
                        (0 until trace.length()).map(trace::getJSONObject).last {
                            it.getString("phase") == "QUEUED" && it.getString("source") == "QUICK_SETTINGS" &&
                                it.getString("action") == "ENABLE"
                        }.getLong("requestId")
                    }

                    stopAfterProfile = FirewallOperations.control(context, FirewallControlTrace.Source.NOTIFICATION, false)
                    assertFalse("A later Off wins immediately, including while profile loading is blocked", ManualFirewallState.intent(prefs))
                    assertTrue(FirewallOperations.hasPendingControls(context))
                    assertFalse("A non-profile stop cannot replay the previous profile payload",
                        prefs.contains("manual_firewall_control_profile_id_v1") ||
                            prefs.contains("manual_firewall_control_profile_json_v1"))
                    stopRequestId = FirewallControlTrace.snapshot(prefs).let { trace ->
                        (0 until trace.length()).map(trace::getJSONObject).last {
                            it.getString("phase") == "QUEUED" && it.getString("source") == "NOTIFICATION" &&
                                it.getString("action") == "DISABLE"
                        }.getLong("requestId")
                    }
                    assertTrue(profileRequestId < stopRequestId)
                    assertTrue(stopAfterProfile.isActive)
                }
                val finalStop = stopAfterProfile.await()
                assertTrue(finalStop.diagnosticSummary(), finalStop.success && finalStop.errors.isEmpty())
                val appliedProfile = completions.single { it.event.requestId == profileRequestId }
                val completedStop = completions.single { it.event.requestId == stopRequestId }
                assertEquals(FirewallControlTrace.Action.ENABLE, appliedProfile.event.action)
                assertEquals(FirewallControlTrace.Result.SUCCESS, appliedProfile.event.result)
                assertEquals("The profile's selected UID was actually verified before the later cleanup", 1,
                    appliedProfile.event.verified)
                assertEquals(queuedProfile.id, appliedProfile.profileId)
                assertEquals(setOf(control), appliedProfile.selected)
                assertTrue("The original profile operation completes before the later Off",
                    completions.indexOf(appliedProfile) < completions.indexOf(completedStop))
                assertEquals(FirewallControlTrace.Action.DISABLE, completedStop.event.action)
                assertFalse(ManualFirewallState.intent(prefs))
                assertFalse(FirewallUtils.loadFirewallEnabled(prefs))
                assertFalse(FirewallOperations.hasPendingControls(context))
                assertTrue(ManualFirewallState.pendingBlocks(prefs).isEmpty())
                assertTrue(ManualFirewallState.pendingAllows(prefs).isEmpty())
                assertEquals(0, PerUidFirewall.readRule(context, targetUid, 9))
                assertEquals(0, PerUidFirewall.readRule(context, controlUid, 9))
                assertEquals("Stopping networking preserves the accepted profile selection", queuedProfile.id,
                    ProfilesStore.activeProfileId(context))
                assertEquals(setOf(control), prefs.getStringSet(FirewallSettings.KEY_SELECTED_APPS, emptySet()))
            } finally {
                FirewallControlTrace.listener = previousListener
            }

            // Automatic profile activation may change the selection, but neither its
            // force-enable field nor the saved preference can undo a later manual OFF.
            prefs.edit().remove(ManualFirewallState.KEY_LAST_REPORT).commit()
            context.sendBroadcast(Intent(context, ProfileControlReceiver::class.java).apply {
                action = FirewallSettings.ACTION_PROFILE_CONTROL
                putExtra(FirewallSettings.EXTRA_PROFILE_ID, profile.id)
                putExtra(ProfileControlReceiver.EXTRA_FORCE_ENABLE, true)
            })
            waitFor("The automatic profile refresh has completed its guarded operation") {
                prefs.contains(ManualFirewallState.KEY_LAST_REPORT)
            }
            assertFalse(ManualFirewallState.intent(prefs))
            assertFalse(FirewallUtils.loadFirewallEnabled(prefs))
            assertTrue(ManualFirewallState.pendingBlocks(prefs).isEmpty())
            assertEquals(0, PerUidFirewall.readRule(context, targetUid, 9))
            assertEquals(setOf(target), prefs.getStringSet(FirewallSettings.KEY_SELECTED_APPS, emptySet()))
        }
    }

    @Test fun freezingOwnsOnlyTheAutomaticRuleAndThawPreservesManualRules() = runBlocking {
        fixtureSession {
            suspend fun change(pkg: String, freeze: Boolean) {
                val result = AppManager.changeFrozen(listOf(pkg), freeze, mode = HailData.MODE_SHIZUKU_DISABLE)
                assertTrue("Confirmed package transition: $result", result.reachedTarget(pkg, freeze))
                assertTrue(result.firewallFailures.toString(), result.firewallFailures.isEmpty())
            }
            try {
                // An inactive manual selection must not be activated globally by freezing another app.
                prefs.edit().putStringSet(FirewallSettings.KEY_SELECTED_APPS, setOf(control)).commit()
                change(target, true)
                assertEquals(2, PerUidFirewall.readRule(context, targetUid, 9))
                assertEquals(0, PerUidFirewall.readRule(context, controlUid, 9))
                assertTrue(target in FreezeFirewall.owners(context))
                assertTrue(target in FreezeFirewall.enabledKeys(context))
                assertFalse(FirewallUtils.loadFirewallEnabled(prefs))
                assertEquals(setOf(control), prefs.getStringSet(FirewallSettings.KEY_SELECTED_APPS, emptySet()))
                change(target, false)
                assertEquals(0, PerUidFirewall.readRule(context, targetUid, 9))
                assertFalse(target in FreezeFirewall.owners(context))
                assertFalse(target in FreezeFirewall.enabledKeys(context))

                // A rule that was manually enabled first remains active through disable and enable.
                prefs.edit().putStringSet(FirewallSettings.KEY_SELECTED_APPS, setOf(target)).commit()
                assertTrue(FirewallUtils.operationErrors().toString(), FirewallUtils.toggle(context, prefs, true))
                assertEquals(2, PerUidFirewall.readRule(context, targetUid, 9))
                change(target, true)
                assertFalse("Manual rule must not become freeze-owned", target in FreezeFirewall.owners(context))
                change(target, false)
                assertEquals(2, PerUidFirewall.readRule(context, targetUid, 9))
                assertTrue(target in FreezeFirewall.enabledKeys(context))
                assertNull(FreezeFirewall.disableExplicitly(context, target))
                assertEquals(0, PerUidFirewall.readRule(context, targetUid, 9))
                assertFalse(target in FreezeFirewall.enabledKeys(context))
                assertTrue("The individual action must not turn off the global firewall", FirewallUtils.loadFirewallEnabled(prefs))

                // Explicit Home removal while frozen is not reacquired on reconciliation.
                assertTrue(FirewallUtils.toggle(context, prefs, false))
                change(target, true)
                assertTrue(target in FreezeFirewall.owners(context))
                assertNull(FreezeFirewall.disableExplicitly(context, target))
                AppManager.reconcileFreezeFirewall(setOf(target))
                assertEquals("A scoped event cannot reacquire explicitly removed protection",
                    0, PerUidFirewall.readRule(context, targetUid, 9))
                assertFalse(target in FreezeFirewall.tracked(context))
                AppManager.reconcileFreezeFirewall()
                assertEquals(0, PerUidFirewall.readRule(context, targetUid, 9))
                assertFalse(target in FreezeFirewall.tracked(context))
                change(target, false)

                // Simulate death after the explicit allow was verified but before the old
                // automatic owner and selection were cleaned up. A frozen package event
                // must finish the durable release, never replay the obsolete deny.
                change(target, true)
                assertTrue(target in FreezeFirewall.owners(context))
                assertTrue(prefs.edit().putStringSet("freeze_firewall_pending_releases_v2", setOf(target)).commit())
                ManualFirewallState.recordRequest(prefs, emptySet(), setOf(target))
                val restoredBeforeCrash = PerUidFirewall.setRules(context,
                    listOf(target to PerUidFirewall.RULE_DEFAULT)).single()
                assertTrue(restoredBeforeCrash.error, restoredBeforeCrash.success)
                AppManager.reconcileFreezeFirewall(setOf(target))
                assertEquals("A durable explicit release wins after interrupted cleanup",
                    0, PerUidFirewall.readRule(context, targetUid, 9))
                assertFalse(target in FreezeFirewall.tracked(context))
                assertFalse(target in ManualFirewallState.pendingBlocks(prefs))
                assertFalse(target in ManualFirewallState.pendingAllows(prefs))
                change(target, false)

                // A manual rule added after freezing survives thaw, while turning manual
                // mode off must not remove a separately owned automatic rule.
                change(target, true)
                prefs.edit().putStringSet(FirewallSettings.KEY_SELECTED_APPS, setOf(target, control)).commit()
                assertTrue(FirewallUtils.operationErrors().toString(), FirewallUtils.toggle(context, prefs, true))
                assertEquals(2, PerUidFirewall.readRule(context, targetUid, 9))
                assertEquals(2, PerUidFirewall.readRule(context, controlUid, 9))
                change(target, false)
                assertFalse(target in FreezeFirewall.owners(context))
                assertEquals(2, PerUidFirewall.readRule(context, targetUid, 9))
                assertTrue(FirewallUtils.toggle(context, prefs, false))
                assertEquals(0, PerUidFirewall.readRule(context, targetUid, 9))
                assertEquals(0, PerUidFirewall.readRule(context, controlUid, 9))

                change(target, true)
                assertTrue("New freeze owns its deny after manual firewall off", target in FreezeFirewall.owners(context))
                assertEquals(2, PerUidFirewall.readRule(context, targetUid, 9))
                prefs.edit().putStringSet(FirewallSettings.KEY_SELECTED_APPS, setOf(control)).commit()
                assertTrue(FirewallUtils.operationErrors().toString(), FirewallUtils.toggle(context, prefs, true))
                assertTrue("Manual enable does not revoke freeze ownership", target in FreezeFirewall.owners(context))

                // Stage the durable result of an unsuccessful manual stop: the requested
                // state is OFF, but the old enabled flag/rule remain until cleanup succeeds.
                // A permanent cleanup failure keeps background retries from racing this check.
                FirewallUtils.stateLock.withLock {
                    ManualFirewallState.recordRequest(prefs, emptySet(), setOf(control), intent = false, replace = true)
                    ManualFirewallState.recordDynamicResults(prefs, emptySet(), setOf(control), emptySet(), emptySet(),
                        mapOf(control to "[UID_RULE_CONFLICT] Staged cleanup failure"))
                }
                assertTrue(FirewallUtils.loadFirewallEnabled(prefs))
                assertFalse(ManualFirewallState.intent(prefs))
                assertEquals(setOf(control), ManualFirewallState.pendingAllows(prefs))
                assertTrue("A delayed package event respects OFF even before cleanup finishes",
                    FirewallUtils.refreshEnabled(context, prefs, control))
                assertTrue(FirewallUtils.toggle(context, prefs, true, onlyIfRequested = true))
                assertTrue(FirewallUtils.applyDelta(context, prefs, listOf(control), true, onlyIfRequested = true))
                assertFalse("Automatic refresh must not restore manual intent", ManualFirewallState.intent(prefs))
                assertTrue(ManualFirewallState.requestedKeys(prefs).isEmpty())
                assertTrue(ManualFirewallState.pendingBlocks(prefs).isEmpty())
                assertEquals("A stale refresh preserves outstanding cleanup", setOf(control), ManualFirewallState.pendingAllows(prefs))
                assertTrue("A stale refresh preserves automatic ownership", target in FreezeFirewall.owners(context))
                assertEquals(2, PerUidFirewall.readRule(context, targetUid, 9))
                assertEquals("The manual rule still needs verified cleanup", 2, PerUidFirewall.readRule(context, controlUid, 9))
                prefs.edit().putBoolean(FirewallSettings.KEY_AUTO_FIREWALL_NEW_APPS, true).commit()
                assertFalse("New-app automation must not target a stopped manual policy",
                    FirewallUtils.applyNewAppPolicy(context, target))
                assertEquals(setOf(control), prefs.getStringSet(FirewallSettings.KEY_SELECTED_APPS, emptySet()))
                prefs.edit().putBoolean(FirewallSettings.KEY_AUTO_FIREWALL_NEW_APPS, false).commit()

                assertTrue(FirewallUtils.toggle(context, prefs, false))
                // A queued package event from the earlier enabled manual policy must be a no-op.
                assertTrue(FirewallUtils.refreshEnabled(context, prefs, control))
                assertTrue(FirewallUtils.toggle(context, prefs, true, onlyIfRequested = true))
                assertTrue(FirewallUtils.applyDelta(context, prefs, listOf(control), true,
                    onlyIfRequested = true))
                assertFalse(FirewallUtils.loadFirewallEnabled(prefs))
                assertTrue("Manual disable does not revoke freeze ownership", target in FreezeFirewall.owners(context))
                assertEquals(2, PerUidFirewall.readRule(context, targetUid, 9))
                assertEquals(0, PerUidFirewall.readRule(context, controlUid, 9))
                assertTrue(target in FreezeFirewall.enabledKeys(context))
                change(target, false)
                assertEquals(0, PerUidFirewall.readRule(context, targetUid, 9))

                // A second automatic target must survive the first target's thaw.
                change(target, true)
                change(control, true)
                AppManager.reconcileFreezeFirewall(setOf(target))
                assertEquals("A scoped scan preserves another automatic rule",
                    2, PerUidFirewall.readRule(context, controlUid, 9))
                assertTrue(control in FreezeFirewall.owners(context))
                change(target, false)
                assertEquals(0, PerUidFirewall.readRule(context, targetUid, 9))
                assertEquals(2, PerUidFirewall.readRule(context, controlUid, 9))
                assertTrue(control in FreezeFirewall.owners(context))
                change(control, false)
                assertEquals(0, PerUidFirewall.readRule(context, controlUid, 9))
                assertTrue(FreezeFirewall.owners(context).isEmpty())
            } finally {
                AppManager.changeFrozen(listOf(target, control), false, mode = HailData.MODE_SHIZUKU_DISABLE)
                FreezeFirewall.disableExplicitly(context, target)
                FreezeFirewall.disableExplicitly(context, control)
            }
        }
    }

    @Test fun failedActivationRestoresOnlyJournalOwnedRules() = runBlocking {
        fixtureSession {
            assertFalse(FirewallUtils.loadFirewallEnabled(prefs))
            assertFalse("Fixture begins with no outstanding journal", PerUidFirewall.hasRecoveryState(context))
            assertEquals(0, PerUidFirewall.readRule(context, targetUid, 9))
            assertEquals(0, PerUidFirewall.readRule(context, controlUid, 9))
            // Model a successfully applied kernel mutation followed by failure before
            // the manual UI enable flag was committed. Use real ownership writes.
            assertTrue(PerUidFirewall.lastError, PerUidFirewall.setChainEnabled(context, true))
            assertRuleResults(PerUidFirewall.setRules(context, listOf(target to PerUidFirewall.RULE_DENY)))
            assertFalse(FirewallUtils.loadFirewallEnabled(prefs))
            assertTrue(PerUidFirewall.hasRecoveryState(context))
            shell("cmd connectivity set-package-networking-enabled false $control")
            waitFor("Foreign fixture deny exists") { PerUidFirewall.readRule(context, controlUid, 9) == 2 }

            val changedBackend = FirewallUtils.recoverResult(context, prefs, WorkingMode.LADB.name)
            assertFalse(changedBackend.success)
            assertTrue(changedBackend.errors.values.any { it.contains("[RECOVERY_REFUSED]") })
            assertEquals(2, PerUidFirewall.readRule(context, targetUid, 9))

            suspend fun assertIntentRefusesRecovery(label: String) {
                assertTrue(label, ManualFirewallState.intent(prefs))
                assertFalse(label, FirewallUtils.loadFirewallEnabled(prefs))
                val journal = PerUidFirewall.journalStatus(context)
                assertTrue(label, journal.readable && journal.recordCount > 0)
                val ownership = context.getSharedPreferences("hail_firewall_ownership", Context.MODE_PRIVATE).all.toMap()
                val pendingIntent = FirewallUtils.recoverResult(context, prefs, WorkingMode.SHIZUKU.name)
                assertFalse(label, pendingIntent.success)
                assertTrue(label, pendingIntent.manualIntent)
                assertFalse(label, pendingIntent.manualEnabled)
                assertFalse(label, pendingIntent.canRecover)
                assertTrue(label, pendingIntent.errors.values.any { it.contains("[RECOVERY_REFUSED]") })
                assertEquals(label, journal, PerUidFirewall.journalStatus(context))
                assertEquals(label, ownership, context.getSharedPreferences("hail_firewall_ownership", Context.MODE_PRIVATE).all.toMap())
                assertEquals(label, 2, PerUidFirewall.readRule(context, targetUid, 9))
                assertEquals(label, 2, PerUidFirewall.readRule(context, controlUid, 9))
                assertEquals(label, true, PerUidFirewall.chainEnabled(context))
            }

            try {
                // The earlier recovery attempt initialized v2 intent to false. Remove it
                // explicitly to exercise the legacy fallback, with no verified-enable marker.
                FirewallUtils.stateLock.withLock {
                    assertTrue(prefs.edit().remove(ManualFirewallState.KEY_INTENT)
                        .putBoolean(FirewallSettings.KEY_FIREWALL_ENABLED, true)
                        .remove(FirewallSettings.KEY_FIREWALL_SAVED_ELAPSED).commit())
                    assertFalse(prefs.contains(ManualFirewallState.KEY_INTENT))
                }
                assertIntentRefusesRecovery("Legacy saved intent prevents recovery")

                // Current intent is authoritative even when the old enabled flag is false.
                FirewallUtils.stateLock.withLock {
                    assertTrue(prefs.edit().putBoolean(FirewallSettings.KEY_FIREWALL_ENABLED, false).commit())
                    ManualFirewallState.recordIntent(prefs, true)
                    assertTrue(prefs.getBoolean(ManualFirewallState.KEY_INTENT, false))
                }
                assertIntentRefusesRecovery("Authoritative saved intent prevents recovery")
            } finally {
                FirewallUtils.stateLock.withLock {
                    // A stale legacy true flag cannot override an explicit modern stop.
                    assertTrue(prefs.edit().putBoolean(FirewallSettings.KEY_FIREWALL_ENABLED, true)
                        .remove(FirewallSettings.KEY_FIREWALL_SAVED_ELAPSED).commit())
                    ManualFirewallState.recordIntent(prefs, false)
                }
            }

            assertFalse(ManualFirewallState.intent(prefs))
            assertFalse(FirewallUtils.loadFirewallEnabled(prefs))
            val recovered = FirewallUtils.recoverResult(context, prefs, WorkingMode.SHIZUKU.name)
            assertTrue(recovered.errors.toString(), recovered.success)
            assertFalse(recovered.recoveryRecords)
            assertFalse(PerUidFirewall.hasRecoveryState(context))
            assertEquals("Own UID restored", 0, PerUidFirewall.readRule(context, targetUid, 9))
            assertEquals("Foreign UID remains blocked", 2, PerUidFirewall.readRule(context, controlUid, 9))
            assertEquals("Foreign chain remains enabled", true, PerUidFirewall.chainEnabled(context))
        }
    }

    @Test fun retainedHelperSnapshotFallbackReadsLiveRulesWithoutMutatingOwnership() = runBlocking {
        fixtureSession {
            assertTrue(PerUidFirewall.lastError, PerUidFirewall.setChainEnabled(context, true))
            assertRuleResults(PerUidFirewall.setRules(context, listOf(target to PerUidFirewall.RULE_DENY)))
            shell("cmd connectivity set-package-networking-enabled false $control")
            waitFor("Foreign fixture deny exists") { PerUidFirewall.readRule(context, controlUid, 9) == 2 }
            val live = requireNotNull(ShizukuUserServiceManager.obtain(context))
            val originalBinder = live.asBinder()
            val journal = context.getSharedPreferences("hail_firewall_ownership", Context.MODE_PRIVATE).all.toMap()
            val protection = FreezeFirewall.tracked(context)
            val hostConnection = ShizukuConnection.refresh()
            assertTrue("Hail is already authorized", hostConnection.ready)
            assertTrue(FirewallShizukuConnection.refresh().ready)
            assertEquals(hostConnection.generation, FirewallShizukuConnection.refresh().generation)
            assertTrue("Existing grant is reused without a new dialog", FirewallShizukuConnection.requestPermission())
            assertEquals(hostConnection.generation, FirewallShizukuConnection.refresh().generation)
            assertEquals(originalBinder, ShizukuUserServiceManager.peek()?.asBinder())
            assertEquals(journal, context.getSharedPreferences("hail_firewall_ownership", Context.MODE_PRIVATE).all.toMap())
            val legacy = object : IShizuWallUserService by live {
                override fun getFirewallSnapshot(): String = "Error: legacy format refusal [SNAPSHOT_MAP_FORMAT]"
            }
            // Simulate only the old helper response, not the capture or Android API.
            // This must exercise the real authorized Shizuku subprocess.
            val result = ShizukuShellExecutor().readFirewallSnapshot(legacy)
            assertTrue("Read-only compatibility capture failed: " + result.substringBefore(';'), result.startsWith("OK 1"))
            val fields = result.split(';').toSet()
            assertTrue("Hail-owned deny remains visible", "9:$targetUid" in fields)
            assertTrue("Foreign deny remains visible", "9:$controlUid" in fields)
            assertEquals(originalBinder, ShizukuUserServiceManager.peek()?.asBinder())
            assertTrue(originalBinder.pingBinder())
            assertEquals(journal, context.getSharedPreferences("hail_firewall_ownership", Context.MODE_PRIVATE).all.toMap())
            assertEquals(protection, FreezeFirewall.tracked(context))
            assertEquals(2, PerUidFirewall.readRule(context, targetUid, 9))
            assertEquals(2, PerUidFirewall.readRule(context, controlUid, 9))

            // Ambiguous OEM rows use real authorized connectivity getters,
            // including a system UID that the legacy helper cannot read.
            val reader = ShizukuSnapshotRuleReader()
            val core9 = reader.read(9, 1000)
            val core12 = reader.read(12, 1000)
            assertEquals(2, reader.read(9, controlUid))
            val synthetic = "current ownerMatch configuration: 2048 OEM_DENY_3_MATCH\n" +
                "sUidOwnerMap:\n1000 OEM_VENDOR_MATCH\n$controlUid OEM_VENDOR_MATCH\nsUidPermissionMap:\n"
            val verified = SystemDaemon.normalizeTrafficSnapshot(synthetic, 36, reader)
            assertTrue(verified.startsWith("OK 1"))
            val expected = mutableSetOf("OK 1", "9:$controlUid")
            if (core9 == 2) expected.add("9:1000")
            if (core12 == 2) expected.add("12:1000")
            if (reader.read(12, controlUid) == 2) expected.add("12:$controlUid")
            assertEquals(expected, verified.split(';').toSet())

            // Exercise the new UID-row layouts with the real authorized
            // getters, including a bare UID and a foreign deny. The layouts
            // are synthetic compatibility fixtures, not captured OEM output.
            val alternate = "current ownerMatch configuration: 2048 OEM_DENY_3_MATCH\n" +
                "sUidOwnerMap:\nUID | FLAGS\nuid=1000\n$controlUid: OEM_DENY_3_MATCH\nsUidPermissionMap:\n"
            assertEquals(expected, SystemDaemon.normalizeTrafficSnapshot(alternate, 36, reader).split(';').toSet())
            // Explicit key/value and bracketed numeric UID fixtures still use
            // the actual authorized connectivity getters, never mocked rules.
            val wrapped = "current ownerMatch configuration: 2048 OEM_DENY_3_MATCH\n" +
                "sUidOwnerMap:\nkey=1000, value=OEM_VENDOR_MATCH\n[$controlUid]: OEM_DENY_3_MATCH\nsUidPermissionMap:\n"
            assertEquals(expected, SystemDaemon.normalizeTrafficSnapshot(wrapped, 36, reader).split(';').toSet())
            // Exercise a reordered, indented map with the real Shizuku rule
            // getters. Peer rows must never be mistaken for owner-map UIDs.
            val reordered = "current ownerMatch configuration: 2048 OEM_DENY_3_MATCH\n" +
                "  sUidOwnerMap:\n   1000 OEM_VENDOR_MATCH\n   $controlUid OEM_VENDOR_MATCH\n" +
                "  sVendorExtraMap:\n   non-owner data\n  sIngressDiscardMap:\n"
            assertEquals(expected, SystemDaemon.normalizeTrafficSnapshot(reordered, 36, reader).split(';').toSet())
            assertEquals(journal, context.getSharedPreferences("hail_firewall_ownership", Context.MODE_PRIVATE).all.toMap())
            assertEquals(originalBinder, ShizukuUserServiceManager.peek()?.asBinder())
        }
    }

    private suspend fun fixtureSession(block: suspend () -> Unit) {
        val arguments = InstrumentationRegistry.getArguments()
        val physical = arguments.getString("hailFirewallDeviceValidation") == "true"
        assumeTrue(arguments.getString("hailCiFixtures") == "true" || physical)
        if (physical) {
            assertEquals("Device validation uses the separate debug package", "com.aistra.hail.debug", context.packageName)
            assertFalse("Turn off the debug app's manual firewall before device validation", ManualFirewallState.intent(prefs))
            assertTrue("Clear debug app automatic protection through its UI first", FreezeFirewall.tracked(context).isEmpty())
            assertFalse("Recover the debug app's outstanding ownership before device validation", PerUidFirewall.hasRecoveryState(context))
        }
        val original = prefs.all.toMap()
        val enabled = listOf(target, control).associateWith(pm::getApplicationEnabledSetting)
        var originalChain: Boolean? = null
        ActivityScenario.launch(MainActivity::class.java).use {
            waitFor("Shizuku binder is available") { Shizuku.pingBinder() }
            if (Shizuku.checkSelfPermission() != PackageManager.PERMISSION_GRANTED) {
                Shizuku.requestPermission(9147)
                requireNotNull(device.wait(Until.findObject(By.pkg("moe.shizuku.privileged.api")
                    .text(Pattern.compile("Allow all the time", Pattern.CASE_INSENSITIVE))), 12_000)).click()
            }
            waitFor("The fixture uses an authorized real shell-backed Shizuku") {
                Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED && Shizuku.getUid() == 2000
            }
            prefs.edit().clear().putString(FirewallSettings.KEY_WORKING_MODE, WorkingMode.SHIZUKU.name)
                .putString(FirewallSettings.KEY_FIREWALL_MODE, FirewallMode.ADAPTIVE.name).commit()
            try {
                originalChain = PerUidFirewall.chainEnabled(context)
                assertNotNull("The Android 16 device must expose observable UID firewall state: ${PerUidFirewall.lastError}", originalChain)
                for (pkg in listOf(target, control)) {
                    shell("pm enable --user ${HPackages.myUserId} $pkg")
                    shell("am force-stop --user ${HPackages.myUserId} $pkg")
                }
                block()
            } finally {
                if (!device.isScreenOn) device.wakeUp()
                device.pressMenu()
                ForegroundDetectionService.stop(context)
                FirewallOperations.toggle(context, false).await()
                waitFor("Accepted controls finish before fixture cleanup", 30_000) {
                    !FirewallOperations.state.value.busy && !FirewallOperations.hasPendingControls(context)
                }
                PerUidFirewall.setChainEnabled(context, false)
                // Only disposable fixture UIDs are touched by this simulated external writer.
                for (pkg in listOf(target, control)) shell("cmd connectivity set-package-networking-enabled true $pkg")
                // On a physical device another firewall could have acquired the chain meanwhile.
                // Its restoration goes only through the ownership-aware Hail cleanup above.
                if (originalChain == false && !physical) shell("cmd connectivity set-chain3-enabled false")
                for ((pkg, state) in enabled) {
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
                restore(original)
            }
        }
    }

    private suspend fun assertBlockedWhileRunning(pkg: String) {
        delay(900) // Drain the single acknowledgement that may already have been in flight.
        val stopped = count(pkg)
        val heartbeat = counter(pkg, "firewall-heartbeat.txt")
        val independent = count(control)
        delay(1800)
        assertEquals("UID firewall prevents acknowledged host traffic", stopped, count(pkg))
        assertTrue("The application is still running", shell("pidof $pkg $pkg:worker").isNotEmpty())
        assertTrue("The worker keeps executing while its traffic is denied", counter(pkg, "firewall-heartbeat.txt") > heartbeat)
        val info = pm.getApplicationInfo(pkg, 0)
        assertTrue(info.enabled)
        assertEquals(0, info.flags and ApplicationInfo.FLAG_STOPPED)
        assertEquals(PackageManager.PERMISSION_GRANTED, pm.checkPermission(Manifest.permission.INTERNET, pkg))
        assertTrue("An unrelated app keeps communicating", count(control) > independent)
    }

    private fun assertRuleResults(results: List<PerUidFirewall.RuleOutcome>) {
        assertTrue(results.isNotEmpty())
        assertTrue(results.joinToString { it.error }, results.all { it.success })
    }

    private fun launch(pkg: String, hostTraffic: Boolean = true) {
        context.startActivity(Intent().setComponent(ComponentName(pkg,
            "com.aistra.hail.testfixture.network.${if (hostTraffic) "FirewallProbeActivity" else "ProbeActivity"}"))
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        assertTrue("Fixture is visible", device.wait(Until.hasObject(By.pkg(pkg)), 10_000))
    }

    private fun openHail() {
        context.startActivity(Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        assertTrue(device.wait(Until.hasObject(By.pkg(context.packageName)), 10_000))
    }

    private fun count(pkg: String) = counter(pkg, "firewall-acks.txt")
    private fun counter(pkg: String, name: String) = shell("run-as $pkg cat files/$name").toLongOrNull() ?: 0
    private fun shell(command: String) = ParcelFileDescriptor.AutoCloseInputStream(
        instrumentation.uiAutomation.executeShellCommand(command)).bufferedReader().use { it.readText().trim() }

    private suspend fun awaitControlNotification(id: Int): Notification {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            assertEquals("Notification-control validation requires the debug app's notification permission",
                PackageManager.PERMISSION_GRANTED, context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS))
        }
        val manager = context.getSystemService(NotificationManager::class.java)
        assertTrue("Notification-control validation requires notifications to be enabled", manager.areNotificationsEnabled())
        var published: Notification? = null
        // Android may defer FGS notification publication after the service and watcher
        // have already started. Await the real notification; never construct a test action.
        waitFor("Android publishes firewall control notification $id", 20_000) {
            published = manager.activeNotifications.firstOrNull { it.id == id }?.notification
            published != null
        }
        return requireNotNull(published)
    }

    private suspend fun waitFor(message: String, timeout: Long = 12_000, predicate: suspend () -> Boolean) {
        val deadline = SystemClock.elapsedRealtime() + timeout
        while (SystemClock.elapsedRealtime() < deadline) {
            if (predicate()) return
            delay(100)
        }
        assertTrue(message, predicate())
    }

    private fun usageStatsPackageMode(): String {
        val output = shell("cmd appops get --user ${HPackages.myUserId} ${context.packageName} GET_USAGE_STATS")
        val mode = Regex("^\\s*(?:GET_USAGE_STATS|android:get_usage_stats):\\s*(allow|ignore|deny|default|foreground)\\b",
            RegexOption.MULTILINE).find(output)?.groupValues?.get(1)
        if (mode != null) return mode
        check("No operations." in output || "Uid mode:" in output) {
            "Could not snapshot Hail's package usage-access mode before fixture mutation"
        }
        // An absent package override must be restored as default; leave any UID override untouched.
        return "default"
    }

    @Suppress("UNCHECKED_CAST")
    private fun restore(snapshot: Map<String, Any?>, targetPreferences: SharedPreferences = prefs) {
        targetPreferences.edit().clear().apply {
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
