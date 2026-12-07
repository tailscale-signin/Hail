package com.aistra.hail.privacy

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
import androidx.test.uiautomator.By
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.Until
import com.aistra.hail.app.AppManager
import com.aistra.hail.app.FreezeActionException
import com.aistra.hail.app.HailApi
import com.aistra.hail.app.HailData
import com.aistra.hail.firewall.FirewallMode
import com.aistra.hail.firewall.WorkingMode
import com.aistra.hail.firewall.firewall.ForegroundTaskProbe
import com.aistra.hail.firewall.firewall.ForegroundTaskWatcher
import com.aistra.hail.firewall.firewall.FirewallTargets
import com.aistra.hail.firewall.firewall.PerUidFirewall
import com.aistra.hail.firewall.privacy.FirewallPrivacy
import com.aistra.hail.firewall.privacy.PrivacyEnforcementCoordinator
import com.aistra.hail.firewall.services.ForegroundDetectionService
import com.aistra.hail.firewall.ui.FirewallOperations
import com.aistra.hail.firewall.ui.MainActivity as FirewallSettings
import com.aistra.hail.firewall.utils.FirewallUtils
import com.aistra.hail.firewall.utils.FreezeFirewall
import com.aistra.hail.firewall.utils.ManualFirewallState
import com.aistra.hail.firewall.utils.MultiUserApps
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
import org.json.JSONObject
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
    private val control = "com.aistra.hail.testfixture.networkcontrol"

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
        fixtureSession(toastEnabled = true) {
            // Use the distinct control fixture so this positive toast is independent
            // of the conditional-policy test's per-app cooldown.
            enable(control)
            await("The event-only observer is connected") {
                ForegroundTaskWatcher.isActive && ForegroundTaskWatcher.observationOnly
            }
            val messages = captureResultToastTextElements(instrumentation, context.packageName) { launchNetwork(control) }
            assertEquals("One toast with the exact message and the app icon's label", expectedFirewallToast, messages)
            assertEquals(2, PerUidFirewall.readRule(context, uid(control), 9))
            await("Observer received the visible fixture") { ForegroundTaskProbe.query(context) == control }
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

    @Test fun hailShortcutThawPreservesManualProtectionAndSuppressesRapidRepeat() = runBlocking {
        fixtureSession(toastEnabled = true) {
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
            assertTrue("A repeat launch inside one minute must stay silent: $reopened", reopened.isEmpty())
            assertEquals("Cooldown never changes the existing manual firewall", 2,
                PerUidFirewall.readRule(context, uid(launcher), 9))
        }
    }

    @Test fun homeRoleSuppressesToastEvenWithVerifiedManualAlwaysBlock() = runBlocking {
        val homePackage = "com.aistra.hail.testfixture.home"
        val homeComponent = ComponentName(homePackage, "$homePackage.HomeActivity")
        fixtureSession(toastEnabled = true, extraFixtures = setOf(homePackage)) {
            assertTrue("Shell component changes require this dedicated fixture to be test-only",
                pm.getApplicationInfo(homePackage, 0).flags and ApplicationInfo.FLAG_TEST_ONLY != 0)
            assertEquals("The HOME alias must begin at its disabled manifest default",
                PackageManager.COMPONENT_ENABLED_STATE_DEFAULT, pm.getComponentEnabledSetting(homeComponent))
            try {
                // This is a disposable alternative HOME handler, never the default
                // launcher. Enable its dedicated alias only for this test.
                val enabled = shell("pm enable --user ${HPackages.myUserId} ${homeComponent.flattenToShortString()}")
                assertEquals("The HOME alias enable must succeed: $enabled",
                    PackageManager.COMPONENT_ENABLED_STATE_ENABLED, pm.getComponentEnabledSetting(homeComponent))
                val home = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME).setPackage(homePackage)
                assertTrue("The fixture must actually advertise HOME",
                    pm.queryIntentActivities(home, PackageManager.MATCH_ALL).any { it.activityInfo.packageName == homePackage })
                enable(homePackage)
                await("The launch observer is connected") {
                    ForegroundTaskWatcher.isActive && ForegroundTaskWatcher.observationOnly
                }
                val messages = captureResultToastTextElements(instrumentation, context.packageName) {
                    launchThroughHail(homePackage)
                }
                assertTrue("A real HOME handler must never show the blanket toast: $messages", messages.isEmpty())
                assertEquals("Suppressing a toast must not remove the verified deny", 2,
                    PerUidFirewall.readRule(context, uid(homePackage), 9))
            } finally {
                val restored = shell("pm default-state --user ${HPackages.myUserId} ${homeComponent.flattenToShortString()}")
                assertEquals("Cleanup must restore the HOME alias manifest default: $restored",
                    PackageManager.COMPONENT_ENABLED_STATE_DEFAULT, pm.getComponentEnabledSetting(homeComponent))
            }
        }
    }

    @Test fun optOutAndStaleKernelRulesSuppressProtectionToasts() = runBlocking {
        fixtureSession(toastEnabled = true) {
            enable(network)
            // Deliver every admission/cancellation on the service's main-thread
            // control path, before Android can deliver another start callback.
            instrumentation.runOnMainSync {
                repeat(6) {
                    FirewallPrivacy.setLaunchToastEnabled(context, true)
                    FirewallPrivacy.setLaunchToastEnabled(context, false)
                }
            }
            assertFalse("The rapid toggle burst finishes opted out", FirewallPrivacy.launchToastEnabled(context))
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

    @Test fun conditionalPoliciesStaySilentEvenWithVerifiedAllNetworkLockdown() = runBlocking {
        fixtureSession(toastEnabled = true) {
            enable(network)
            assertFalse("The disposable fixture starts without an app-owned lockdown operation",
                PrivacyLockdownStore.hasRecord(context))
            val identity = requireNotNull(PrivacyAutomationSafety.identity(context, network))
            val cases = listOf(
                FirewallMode.SMART_FOREGROUND to FirewallTargets.APP_MODE_INHERIT,
                FirewallMode.SCREEN_LOCK_MODE to FirewallTargets.APP_MODE_INHERIT,
                FirewallMode.HYBRID to FirewallTargets.APP_MODE_SMART_FOREGROUND,
                FirewallMode.HYBRID to FirewallTargets.APP_MODE_SCREEN_LOCK
            )
            try {
                // Activity resumes run the real lockdown recovery path. A coordinator-only
                // deny is an orphan when there is no requested app ledger, and recovery must
                // release it. Model an active lockdown after the user explicitly thawed its
                // app: the freeze override leaves its independent network owner intact.
                PrivacyLockdownStore.update(context) {
                    LockdownLedger(requested = true, mode = HailData.MODE_SHIZUKU_DISABLE,
                        targets = setOf(network), identities = mapOf(network to identity))
                        .relinquish(setOf(network))
                }
                val recovered = PrivacyLockdownController.recover(context)
                assertTrue("The complete operation survives real recovery: $recovered",
                    recovered.requested && recovered.pending == 0)
                for ((mode, appMode) in cases) {
                    prefs.edit().putString(FirewallSettings.KEY_FIREWALL_MODE, mode.name)
                        .putString(FirewallSettings.KEY_APP_MODES, JSONObject().put(network, appMode).toString()).commit()
                    // Keep a separately owned, freshly verified all-network deny. A conditional
                    // choice must stay silent even while stronger or stale evidence is present.
                    val locked = PrivacyEnforcementCoordinator.acquireLockdown(context, setOf(network))
                    assertTrue(locked.toString(), locked.failed.isEmpty() && network in locked.verified)
                    assertTrue(network in FreezeFirewall.activeKeys(context))
                    val messages = captureResultToastTextElements(instrumentation, context.packageName) {
                        if (mode == FirewallMode.HYBRID) launchThroughHail(network) else launchNetwork()
                    }
                    assertTrue("$mode/$appMode must never show the blanket protection toast: $messages", messages.isEmpty())
                    assertTrue("$mode/$appMode retains the requested lockdown operation",
                        PrivacyLockdownStore.read(context).requested &&
                            network in PrivacyEnforcementCoordinator.lockdownKeys(context))
                    assertEquals("$mode/$appMode: suppressing feedback must not remove the independent deny", 2,
                        PerUidFirewall.readRule(context, uid(network), 9))
                    openHail()
                }

                prefs.edit().putString(FirewallSettings.KEY_FIREWALL_MODE, FirewallMode.HYBRID.name)
                    .putString(FirewallSettings.KEY_APP_MODES, "{}").commit()
                val locked = PrivacyEnforcementCoordinator.acquireLockdown(context, setOf(network))
                assertTrue(locked.toString(), locked.failed.isEmpty() && network in locked.verified)
                val always = captureResultToastTextElements(instrumentation, context.packageName) { launchThroughHail(network) }
                assertEquals("Always/all-network still produces exactly one toast", expectedFirewallToast, always)
            } finally {
                prefs.edit().putString(FirewallSettings.KEY_FIREWALL_MODE, FirewallMode.DEFAULT.name)
                    .remove(FirewallSettings.KEY_APP_MODES).commit()
                // Resume recovery also updates the application runtime; release through the
                // same owner so its in-memory requested state cannot leak into another test.
                PrivacyRuntime.requestLockdownChange(context, false).join()
                assertFalse("Cleanup removes the complete lockdown record", PrivacyLockdownStore.hasRecord(context))
                assertTrue("Cleanup releases the independent network owner",
                    PrivacyEnforcementCoordinator.trackedLockdownKeys(context).isEmpty())
                assertFalse("Cleanup resets application-owned lockdown state", PrivacyRuntime.state.value.lockdownRequested)
                assertEquals("Cleanup leaves no pending lockdown work", 0, PrivacyRuntime.state.value.pending)
            }
        }
    }

    @Test fun meteredOnlyChoiceStaysSilentEvenWithAllNetworkLockdown() = runBlocking {
        fixtureSession(toastEnabled = true) {
            enable(network)
            try {
                prefs.edit().putStringSet(FirewallSettings.KEY_MOBILE_ONLY_APPS, setOf(network)).commit()
                val locked = PrivacyEnforcementCoordinator.acquireLockdown(context, setOf(network))
                assertTrue(locked.toString(), locked.failed.isEmpty() && network in locked.verified)
                assertTrue(network in FreezeFirewall.activeKeys(context))
                val messages = captureResultToastTextElements(instrumentation, context.packageName) { launchNetwork() }
                assertTrue("Metered-only never claims blanket protection, even with an independent deny", messages.isEmpty())
                assertEquals("The read-only toast check preserves the stronger lockdown rule", 2,
                    PerUidFirewall.readRule(context, uid(network), 9))
            } finally {
                prefs.edit().remove(FirewallSettings.KEY_MOBILE_ONLY_APPS).commit()
            }
        }
    }

    @Test fun staleManualDenyIsRepairedBeforeShortcutTrafficCanEscape() = runBlocking {
        fixtureSession {
            launchHostTraffic(control)
            launchHostTraffic(network)
            val baseline = acknowledgements(network)
            val controlBaseline = acknowledgements(control)
            await("Both fixtures exchange actual host TCP traffic") {
                acknowledgements(network) >= baseline + 3 && acknowledgements(control) >= controlBaseline + 3
            }
            openHail()
            enable(network)
            val frozen = AppManager.changeFrozen(listOf(network), true, mode = HailData.MODE_SHIZUKU_DISABLE)
            assertTrue(frozen.toString(), frozen.reachedTarget(network, true))
            await("Freezing stops the target worker before the fault is injected") {
                shell("pidof $network $network:worker").isEmpty()
            }
            shell("cmd connectivity set-package-networking-enabled true $network")
            assertEquals("Inject an externally lost deny while the app is frozen", 0,
                PerUidFirewall.readRule(context, uid(network), 9))
            assertTrue("The request still authorizes restoring this exact app", ManualFirewallState.intent(prefs))
            assertTrue(network in ManualFirewallState.requestedKeys(prefs))
            val beforeLaunch = acknowledgements(network)
            val beforeHeartbeat = counter(network, "firewall-heartbeat.txt")
            val beforeControl = acknowledgements(control)
            launchThroughHail(network)
            await("The thawed worker is actually executing") {
                counter(network, "firewall-heartbeat.txt") > beforeHeartbeat
            }
            delay(1_800)
            assertTrue(pm.getApplicationInfo(network, 0).enabled)
            assertEquals("Manual denial is repaired by the actual shortcut launch path", 2,
                PerUidFirewall.readRule(context, uid(network), 9))
            assertEquals("No host packet was acknowledged across thaw and protected launch", beforeLaunch,
                acknowledgements(network))
            assertTrue("An unrelated live app continues exchanging traffic", acknowledgements(control) > beforeControl)
        }
    }

    @Test fun unavailableBackendStopsStrictLaunchBeforeUnfreezing() = runBlocking {
        fixtureSession {
            enable(launcher)
            val frozen = AppManager.changeFrozen(listOf(launcher), true, mode = HailData.MODE_SHIZUKU_DISABLE)
            assertTrue(frozen.toString(), frozen.reachedTarget(launcher, true))
            PrivacyEnforcementCoordinator.setLaunchGuardEnabled(context, true)
            PrivacyEnforcementCoordinator.setStrictLaunch(context, true)
            shell("cmd connectivity set-package-networking-enabled true $launcher")
            assertEquals(0, PerUidFirewall.readRule(context, uid(launcher), 9))
            // The package backend remains authorized Shizuku; the fixture has no LADB daemon.
            prefs.edit().putString(FirewallSettings.KEY_WORKING_MODE, WorkingMode.LADB.name).commit()
            try {
                assertFalse("The selected firewall backend is actually unavailable", FirewallUtils.checkBackendReady(context, false))
                var beforeUnfreezeCalled = false
                val result = runCatching {
                    AppManager.prepareLaunch(launcher, mode = HailData.MODE_SHIZUKU_DISABLE, trace = null,
                        beforeUnfreeze = { beforeUnfreezeCalled = true })
                }
                assertTrue("Strict launch must report the guard failure", result.exceptionOrNull() is FreezeActionException)
                assertNull("No launch Intent may escape the guard", result.getOrNull())
                assertFalse("The guard runs before any thaw callback", beforeUnfreezeCalled)
                assertFalse("The app must stay frozen after failed protection", pm.getApplicationInfo(launcher, 0).enabled)
            } finally {
                prefs.edit().putString(FirewallSettings.KEY_WORKING_MODE, WorkingMode.SHIZUKU.name).commit()
            }
        }
    }

    @Test fun cachedSecondaryUidCannotAuthorizeRuleEditsWithoutLiveIdentity() = runBlocking {
        fixtureSession {
            val key = "10:com.aistra.hail.testfixture.retired"
            val uid = 1_012_345
            val savedModes = JSONObject().put(key, FirewallTargets.APP_MODE_SCREEN_LOCK).toString()
            val cacheClass = MultiUserApps::class.java
            val cacheLock = cacheClass.getDeclaredField("cacheLock").apply { isAccessible = true }.get(null)
            val cacheFields = listOf("memoryCache", "cacheLoaded").associateWith { name ->
                cacheClass.getDeclaredField(name).apply { isAccessible = true }
            }
            val originalCache = synchronized(cacheLock) {
                cacheFields.mapValues { it.value.get(null) }.also {
                    cacheFields.getValue("memoryCache").set(null, MultiUserApps.Snapshot(
                        listOf(MultiUserApps.SecondaryApp(10, "com.aistra.hail.testfixture.retired", uid)),
                        mapOf(10 to "Cached profile")))
                    cacheFields.getValue("cacheLoaded").setBoolean(null, true)
                }
            }
            try {
                prefs.edit().putString(FirewallSettings.KEY_WORKING_MODE, WorkingMode.LADB.name)
                    .putString(FirewallSettings.KEY_FIREWALL_MODE, FirewallMode.DEFAULT.name)
                    .putString(FirewallSettings.KEY_APP_MODES, savedModes).commit()
                assertFalse("The selected backend cannot inspect the cached profile", FirewallUtils.checkBackendReady(context, false))
                assertEquals("Retain genuine display-cache evidence for the regression", uid,
                    PerUidFirewall.resolveUid(context, key))
                assertNull("Live profile identity cannot be inferred from that cache",
                    PerUidFirewall.resolveUidChecked(context, key))
                val outcome = runCatching {
                    FirewallOperations.appModes(context, mapOf(key to uid), FirewallTargets.APP_MODE_INHERIT).await()
                }
                assertTrue("Rule edits must reject unavailable live installation identity", outcome.exceptionOrNull() is IllegalStateException)
                assertEquals("Rejection must precede global-mode migration", FirewallMode.DEFAULT.name,
                    prefs.getString(FirewallSettings.KEY_FIREWALL_MODE, null))
                assertEquals("Rejection must preserve the saved per-app rule", savedModes,
                    prefs.getString(FirewallSettings.KEY_APP_MODES, null))
                assertFalse("A rejected settings edit cannot enable the firewall", ManualFirewallState.intent(prefs))
            } finally {
                prefs.edit().putString(FirewallSettings.KEY_WORKING_MODE, WorkingMode.SHIZUKU.name)
                    .putString(FirewallSettings.KEY_FIREWALL_MODE, FirewallMode.DEFAULT.name)
                    .remove(FirewallSettings.KEY_APP_MODES).commit()
                synchronized(cacheLock) {
                    cacheFields.forEach { (name, field) -> field.set(null, originalCache.getValue(name)) }
                }
            }
        }
    }

    @Test fun lockdownAndManualFirewallRetainIndependentOwnership() = runBlocking {
        fixtureSession {
            enable(launcher)
            val first = PrivacyEnforcementCoordinator.acquireLockdown(context, setOf(launcher))
            assertTrue(first.toString(), first.failed.isEmpty() && launcher in first.verified)
            val released = PrivacyEnforcementCoordinator.releaseLockdown(context, setOf(launcher))
            assertTrue(released.toString(), released.failed.isEmpty())
            assertTrue("Ending lockdown preserves independent manual intent", ManualFirewallState.intent(prefs))
            assertEquals("Ending lockdown preserves the manual deny", 2, PerUidFirewall.readRule(context, uid(launcher), 9))
            val second = PrivacyEnforcementCoordinator.acquireLockdown(context, setOf(launcher))
            assertTrue(second.toString(), second.failed.isEmpty() && launcher in second.verified)
            val off = FirewallUtils.toggleResult(context, prefs, false)
            assertTrue(off.diagnosticSummary(), off.success && off.errors.isEmpty())
            assertFalse("Manual Off is recorded immediately", ManualFirewallState.intent(prefs))
            assertTrue(launcher in PrivacyEnforcementCoordinator.lockdownKeys(context))
            assertEquals("Manual Off cannot tear down the separate lockdown deny", 2,
                PerUidFirewall.readRule(context, uid(launcher), 9))
            assertEquals(true, PerUidFirewall.chainEnabled(context))
            val finished = PrivacyEnforcementCoordinator.releaseLockdown(context, setOf(launcher))
            assertTrue(finished.toString(), finished.failed.isEmpty())
            assertTrue(PrivacyEnforcementCoordinator.trackedLockdownKeys(context).isEmpty())
            assertEquals("The final owner releases its own deny", 0, PerUidFirewall.readRule(context, uid(launcher), 9))
            assertFalse("Release does not resurrect manual intent", ManualFirewallState.intent(prefs))
        }
    }

    @Test fun unrelatedThawCannotClearLockdownAfterEvidenceInvalidation() = runBlocking {
        fixtureSession {
            val locked = PrivacyEnforcementCoordinator.acquireLockdown(context, setOf(launcher))
            assertTrue(locked.toString(), locked.failed.isEmpty() && launcher in locked.verified)
            val frozen = AppManager.changeFrozen(listOf(network), true, mode = HailData.MODE_SHIZUKU_DISABLE)
            assertTrue(frozen.toString(), frozen.reachedTarget(network, true))
            assertTrue("The unrelated app owns an automatic freeze rule", network in FreezeFirewall.owners(context))
            PrivacyEnforcementCoordinator.invalidate()
            val thawed = AppManager.changeFrozen(listOf(network), false, mode = HailData.MODE_SHIZUKU_DISABLE)
            assertTrue(thawed.toString(), thawed.reachedTarget(network))
            assertFalse(network in FreezeFirewall.owners(context))
            assertTrue("Durable lockdown ownership remains even when its receipt was invalidated",
                launcher in PrivacyEnforcementCoordinator.lockdownKeys(context))
            assertEquals("The last unrelated thaw cannot release lockdown's kernel rule", 2,
                PerUidFirewall.readRule(context, uid(launcher), 9))
            assertEquals(true, PerUidFirewall.chainEnabled(context))
        }
    }

    @Test fun releasingLockdownPreservesMeteredOnlyManualRule() = runBlocking {
        fixtureSession {
            assertTrue("The standard Android device gate must support metered UID rules", PerUidFirewall.supportsMobileOnly(context))
            prefs.edit().putStringSet(FirewallSettings.KEY_SELECTED_APPS, setOf(launcher))
                .putStringSet(FirewallSettings.KEY_MOBILE_ONLY_APPS, setOf(launcher)).commit()
            val manual = FirewallUtils.toggleResult(context, prefs, true)
            assertTrue(manual.diagnosticSummary(), manual.success && manual.errors.isEmpty())
            assertEquals(2, PerUidFirewall.readRule(context, uid(launcher), 12))
            assertEquals(0, PerUidFirewall.readRule(context, uid(launcher), 9))
            val locked = PrivacyEnforcementCoordinator.acquireLockdown(context, setOf(launcher))
            assertTrue(locked.toString(), locked.failed.isEmpty() && launcher in locked.verified)
            assertEquals("Lockdown adds all-network protection", 2, PerUidFirewall.readRule(context, uid(launcher), 9))
            assertEquals("Acquisition retains the independent metered deny", 2, PerUidFirewall.readRule(context, uid(launcher), 12))
            val released = PrivacyEnforcementCoordinator.releaseLockdown(context, setOf(launcher))
            assertTrue(released.toString(), released.failed.isEmpty())
            assertEquals("Only lockdown's all-network rule is released", 0, PerUidFirewall.readRule(context, uid(launcher), 9))
            assertEquals("The independently requested metered rule remains", 2, PerUidFirewall.readRule(context, uid(launcher), 12))
            assertTrue(ManualFirewallState.intent(prefs))
            assertTrue(launcher in ManualFirewallState.requestedKeys(prefs))
            assertTrue(launcher in PerUidFirewall.mobileOnlyKeys(context))
        }
    }

    @Test fun originalUidFenceRejectsDenyVerificationAndReleaseWithoutChangingTraffic() = runBlocking {
        fixtureSession {
            launchHostTraffic(control)
            launchHostTraffic(network)
            val initial = acknowledgements(network)
            val initialControl = acknowledgements(control)
            await("Both fixtures exchange actual host traffic before the identity fault") {
                acknowledgements(network) >= initial + 3 && acknowledgements(control) >= initialControl + 3
            }
            val originalUid = uid(network)
            val correctIdentity = mapOf(network to originalUid)
            val wrongIdentity = mapOf(network to uid(control))
            assertNotEquals("Fixtures must have distinct installation identities", originalUid, uid(control))
            assertTrue("The test obtains the shared chain through the typed ownership API",
                PerUidFirewall.setChainEnabled(context, true))
            val refusedDeny = PerUidFirewall.setAlwaysRules(context,
                listOf(network to PerUidFirewall.RULE_DENY), expectedUids = wrongIdentity).single()
            assertFalse("A changed UID cannot acquire a deny", refusedDeny.success)
            assertEquals("The rejected deny leaves the actual UID unchanged", 0,
                PerUidFirewall.readRule(context, originalUid, 9))
            val stillAllowed = acknowledgements(network)
            await("The rejected deny leaves actual target traffic accessible") {
                acknowledgements(network) >= stillAllowed + 3
            }
            val appliedDeny = PerUidFirewall.setAlwaysRules(context,
                listOf(network to PerUidFirewall.RULE_DENY), expectedUids = correctIdentity).single()
            assertTrue(appliedDeny.error, appliedDeny.success)
            assertTrue("Readback verifies the recorded installation identity",
                PerUidFirewall.verifyAlwaysRules(context, listOf(network), expectedUids = correctIdentity).single().success)
            assertFalse("Readback cannot verify protection for the wrong installation identity",
                PerUidFirewall.verifyAlwaysRules(context, listOf(network), expectedUids = wrongIdentity).single().success)
            // Allow an already completed host response to settle before measuring denial.
            delay(1_300)
            val blockedAcks = acknowledgements(network)
            val runningHeartbeat = counter(network, "firewall-heartbeat.txt")
            val liveControl = acknowledgements(control)
            val refusedRelease = PerUidFirewall.setAlwaysRules(context,
                listOf(network to PerUidFirewall.RULE_DEFAULT), expectedUids = wrongIdentity).single()
            assertFalse("A changed UID cannot release a deny", refusedRelease.success)
            assertEquals("The rejected release preserves the live all-network deny", 2,
                PerUidFirewall.readRule(context, originalUid, 9))
            await("The protected target remains running and attempts more traffic") {
                counter(network, "firewall-heartbeat.txt") >= runningHeartbeat + 2
            }
            assertEquals("The rejected release does not leak acknowledged host traffic", blockedAcks,
                acknowledgements(network))
            assertTrue("The unrelated control remains connected", acknowledgements(control) > liveControl)
            val released = PerUidFirewall.setAlwaysRules(context,
                listOf(network to PerUidFirewall.RULE_DEFAULT), expectedUids = correctIdentity).single()
            assertTrue(released.error, released.success)
            await("The correctly identified owner can release and restore real traffic") {
                acknowledgements(network) >= blockedAcks + 3
            }
        }
    }

    private fun launchHostTraffic(pkg: String) {
        context.startActivity(Intent().setComponent(ComponentName(pkg,
            "com.aistra.hail.testfixture.network.FirewallProbeActivity")).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        assertTrue(device.wait(Until.hasObject(By.pkg(pkg)), 10_000))
    }
    private fun acknowledgements(pkg: String) = counter(pkg, "firewall-acks.txt")
    private fun counter(pkg: String, name: String) = shell("run-as $pkg cat files/$name").toLongOrNull() ?: 0

    private suspend fun enable(pkg: String) {
        prefs.edit().putStringSet(FirewallSettings.KEY_SELECTED_APPS, setOf(pkg)).commit()
        val result = FirewallUtils.toggleResult(context, prefs, true)
        assertTrue(result.diagnosticSummary(), result.success && result.errors.isEmpty())
        assertEquals(2, PerUidFirewall.readRule(context, uid(pkg), 9))
    }

    private fun launchNetwork(pkg: String = network) {
        context.startActivity(Intent().setComponent(ComponentName(pkg,
            "com.aistra.hail.testfixture.network.ProbeActivity")).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        assertTrue("The external fixture is visible", device.wait(Until.hasObject(By.pkg(pkg)), 10_000))
    }

    private fun launchThroughHail(pkg: String = launcher) {
        context.startActivity(Intent(context, InternalActionActivity::class.java)
            .setAction(HailApi.ACTION_LAUNCH)
            .putExtra(HailData.KEY_PACKAGE, pkg)
            .putExtra(HailApi.EXTRA_ORIGIN, HailApi.SHORTCUT)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        assertTrue("Hail's real shortcut opens the fixture", device.wait(Until.hasObject(By.pkg(pkg)), 12_000))
    }

    private fun openHail() {
        context.startActivity(Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        assertTrue(device.wait(Until.hasObject(By.pkg(context.packageName)), 10_000))
    }

    private suspend fun fixtureSession(toastEnabled: Boolean = false, extraFixtures: Set<String> = emptySet(),
                                       block: suspend () -> Unit) {
        assumeTrue(InstrumentationRegistry.getArguments().getString("hailCiFixtures") == "true")
        assertEquals("com.aistra.hail.debug", context.packageName)
        assertTrue("Kernel policy fixtures require a disposable emulator",
            shell("getprop ro.kernel.qemu") == "1" || shell("getprop ro.boot.qemu") == "1")
        val original = prefs.all.toMap()
        val originalHail = hailPrefs.all.toMap()
        val enabled = (listOf(network, launcher, control) + extraFixtures).associateWith(pm::getApplicationEnabledSetting)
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
                .putBoolean(FirewallPrivacy.KEY_LAUNCH_TOAST, toastEnabled).commit()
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
                        prefs.edit().putString(FirewallSettings.KEY_WORKING_MODE, WorkingMode.SHIZUKU.name).commit()
                        PrivacyEnforcementCoordinator.releaseLockdown(context,
                            PrivacyEnforcementCoordinator.trackedLockdownKeys(context))
                        FirewallPrivacy.setLaunchToastEnabled(context, false)
                        for (pkg in enabled.keys) {
                            AppManager.changeFrozen(listOf(pkg), false, mode = HailData.MODE_SHIZUKU_DISABLE)
                            FreezeFirewall.disableExplicitly(context, pkg)
                        }
                        ForegroundDetectionService.stop(context)
                        FirewallOperations.toggle(context, false).await()
                        await("The observer retires through its own foreground lifecycle") {
                            !ForegroundTaskWatcher.isActive
                        }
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
