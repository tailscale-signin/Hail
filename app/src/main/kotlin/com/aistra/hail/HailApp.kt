package com.aistra.hail

import android.app.Application
import android.app.Activity
import android.app.UiModeManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.content.pm.PackageManager
import androidx.appcompat.app.AppCompatDelegate
import androidx.core.content.ContextCompat
import androidx.core.content.getSystemService
import androidx.core.view.OneShotPreDrawListener
import com.aistra.hail.app.AppManager
import com.aistra.hail.app.AppMetadataRepository
import com.aistra.hail.app.FreezeReconcileRequests
import com.aistra.hail.app.HailData
import com.aistra.hail.app.LauncherChangeSignals
import com.aistra.hail.privacy.PrivacyRuntime
import com.aistra.hail.rog.power.BatterySaverRuntime
import com.aistra.hail.services.AutoFreezeService
import com.aistra.hail.services.AutoFreezeState
import com.aistra.hail.shortcut.ShortcutBatchController
import com.aistra.hail.shortcut.ShortcutPinStaging
import com.aistra.hail.utils.HDhizuku
import com.aistra.hail.utils.HTarget
import com.aistra.hail.utils.HPackages
import com.aistra.hail.utils.HShortcuts
import com.aistra.hail.utils.HLog
import com.aistra.hail.utils.DecisionLog
import com.aistra.hail.utils.HUI
import com.aistra.hail.utils.ShizukuConnection
import com.aistra.hail.utils.AppIconCache
import com.aistra.hail.firewall.shizuku.FirewallShizukuConnection
import com.aistra.hail.firewall.utils.MultiUserApps
import com.aistra.hail.firewall.utils.FirewallControlTrace
import com.aistra.hail.firewall.trackers.TrackerRuntime
import com.aistra.hail.utils.DecisionTrace
import kotlinx.coroutines.flow.map
import com.aistra.hail.widget.HomeSurfaceReceiver
import com.aistra.hail.widget.HomeSurfaceRefresh
import kotlinx.coroutines.*
import java.io.File

class HailApp : Application() {
    override fun onCreate() {
        super.onCreate()
        com.aistra.hail.utils.PlatformDebugDiagnostics.enableBlockedLaunchDetection()
        app = this
        // Exclude the ASUS shortcut on other manufacturers, including restored installations.
        com.aistra.hail.rog.RogDevice.configureChargingTile(this)
        registerActivityLifecycleCallbacks(object : ActivityLifecycleCallbacks {
            override fun onActivityResumed(activity: Activity) {
                com.aistra.hail.privacy.HailPrivacySettings.applyRecentsPrivacy(activity)
                ShizukuConnection.refreshAsync()
                if (activity is com.aistra.hail.ui.main.MainActivity)
                    com.aistra.hail.charging.ChargingMonitorService.resumeIfNeeded(activity)
                scheduleMaintenanceAfterDraw(activity)
                if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return
                // Transparent shortcut activities must not start an unrelated full UID
                // scan on the launch path. Explicit and backend/package events still run.
                if (activity is com.aistra.hail.ui.main.MainActivity &&
                    resumeFirewallRecheck.admit(android.os.SystemClock.elapsedRealtime())) {
                    scheduleFreezeFirewallReconcile()
                }
                PrivacyRuntime.requestRecovery(app)
                val version = ShortcutPinStaging.recoveryVersion()
                appScope.launch(shortcutDispatcher) {
                    try {
                        ShortcutBatchController.initialize(app)
                        ShortcutPinStaging.reconcileAfterResume(app, version)
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (error: Exception) {
                        HLog.e(error)
                    }
                }
            }
            override fun onActivityCreated(activity: Activity, state: Bundle?) = Unit
            override fun onActivityStarted(activity: Activity) = Unit
            override fun onActivityPaused(activity: Activity) = Unit
            override fun onActivityStopped(activity: Activity) {
                if (activity is com.aistra.hail.ui.main.MainActivity) {
                    maintenanceDraw?.removeListener()
                    maintenanceDraw = null
                }
            }
            override fun onActivitySaveInstanceState(activity: Activity, state: Bundle) = Unit
            override fun onActivityDestroyed(activity: Activity) = Unit
        })
        ShizukuConnection.initialize()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            installFirewallControlLogging()
            FirewallShizukuConnection.install(object : FirewallShizukuConnection.Host {
                private fun ShizukuConnection.State.firewallState() = FirewallShizukuConnection.State(
                    FirewallShizukuConnection.Status.valueOf(status.name), generation
                )
                override val states = ShizukuConnection.state.map { it.firewallState() }
                override fun refresh() = ShizukuConnection.refresh().firewallState()
                override suspend fun requestPermission() = ShizukuConnection.requestPermission()
            })
            com.aistra.hail.firewall.ui.FirewallTheme.initialize(R.style.Theme_Hail)
            com.aistra.hail.firewall.FirewallRuntime.initialize(this)
        }
        PrivacyRuntime.initialize(this)
        BatterySaverRuntime.initialize(this)
        appScope.launch {
            ShizukuConnection.state.collect {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R)
                    com.aistra.hail.firewall.utils.FreezeFirewall.invalidateUnsupportedAcquisitions()
                if (it.ready) {
                    scheduleFreezeFirewallReconcile()
                    PrivacyRuntime.requestRecovery(app)
                } else PrivacyRuntime.onBackendUnavailable(app)
            }
        }
        // DirtyDataUpdater.update(app)
        setAppTheme(HailData.appTheme)
        if (HailData.workingMode.startsWith(HailData.DHIZUKU)) HDhizuku.init()
        val packages = IntentFilter().apply {
            addAction(Intent.ACTION_PACKAGE_ADDED)
            addAction(Intent.ACTION_PACKAGE_REMOVED)
            addAction(Intent.ACTION_PACKAGE_CHANGED)
            addAction(Intent.ACTION_PACKAGE_REPLACED)
            addDataScheme("package")
        }
        ContextCompat.registerReceiver(this, HomeSurfaceReceiver(), packages, ContextCompat.RECEIVER_NOT_EXPORTED)
        ContextCompat.registerReceiver(this, object : android.content.BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                MultiUserApps.invalidate()
                AppMetadataRepository.invalidate()
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R)
                    com.aistra.hail.firewall.utils.FreezeFirewall.invalidateUnsupportedAcquisitions()
                TrackerRuntime.onForeground(context, force = true)
            }
        }, IntentFilter().apply {
            addAction(Intent.ACTION_MANAGED_PROFILE_ADDED)
            addAction(Intent.ACTION_MANAGED_PROFILE_REMOVED)
            addAction(Intent.ACTION_MANAGED_PROFILE_AVAILABLE)
            addAction(Intent.ACTION_MANAGED_PROFILE_UNAVAILABLE)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) addAction(Intent.ACTION_MANAGED_PROFILE_UNLOCKED)
        }, ContextCompat.RECEIVER_NOT_EXPORTED)
        ContextCompat.registerReceiver(this, object : android.content.BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                val pkg = intent.data?.schemeSpecificPart ?: return
                LauncherChangeSignals.changed(pkg)
                AppManager.invalidateAutomaticFreezeRestriction(pkg)
                val removed = intent.action == Intent.ACTION_PACKAGE_REMOVED &&
                    !intent.getBooleanExtra(Intent.EXTRA_REPLACING, false)
                if (removed) AppManager.onPackageRemoved(pkg)
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R)
                    com.aistra.hail.firewall.utils.FreezeFirewall.invalidateUnsupportedAcquisitions(pkg)
                TrackerRuntime.onPackageChanged(context, intent)
                PrivacyRuntime.onPackageChanged(context, pkg, removed)
                if (BatterySaverRuntime.state.value.apps.any { it.pkg == pkg }) BatterySaverRuntime.refresh()
                if (pkg in com.aistra.hail.firewall.utils.FreezeFirewall.tracked(context))
                    scheduleFreezeFirewallReconcile(setOf(pkg))
            }
        }, packages, ContextCompat.RECEIVER_NOT_EXPORTED)
        appScope.launch {
            AppManager.changes.collect {
                HomeSurfaceRefresh.schedule(app)
            }
        }
    }

    private val appScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    private fun installFirewallControlLogging() {
        val traces = linkedMapOf<Long, DecisionTrace>()
        FirewallControlTrace.listener = { event ->
            synchronized(traces) {
                val trace = traces[event.requestId] ?: DecisionLog.begin("firewall_control", event.action.name)?.also {
                    if (traces.size >= 64) traces.remove(traces.keys.first())
                    traces[event.requestId] = it
                }
                trace?.event(event.phase.name.lowercase(java.util.Locale.ROOT), null,
                    "controlSource" to event.source.name, "controlRequest" to event.requestId,
                    "requestedEnabled" to event.requestedEnabled, "manualIntent" to event.manualIntent,
                    "result" to event.result?.name, "protection" to event.protection?.name,
                    "verified" to event.verified, "pending" to event.pending,
                    "automaticProtection" to event.automaticProtection,
                    "categories" to event.categories.sorted().joinToString(","),
                    "outstandingFailures" to event.outstandingFailures,
                    "outstandingCategories" to event.outstandingCategories.sorted().joinToString(","),
                    "controlDurationMs" to event.durationMs)
                if (event.phase == FirewallControlTrace.Phase.COMPLETED || event.phase == FirewallControlTrace.Phase.FAILED) {
                    trace?.complete(event.result?.name ?: event.phase.name,
                        "controlSource" to event.source.name, "controlRequest" to event.requestId,
                        "requestedEnabled" to event.requestedEnabled, "protection" to event.protection?.name,
                        "verified" to event.verified, "pending" to event.pending,
                        "categories" to event.categories.sorted().joinToString(","),
                        "outstandingFailures" to event.outstandingFailures,
                        "controlDurationMs" to event.durationMs)
                    traces.remove(event.requestId)
                }
            }
        }
    }
    private val shortcutDispatcher = Dispatchers.IO.limitedParallelism(1)
    private val autoFreezeScanDispatcher = Dispatchers.IO.limitedParallelism(1)
    private var serviceUpdate: Job? = null
    private var firewallReconcile: Job? = null
    private val firewallReconcileRequests = FreezeReconcileRequests()
    private var shortcutIconRepair: Job? = null
    private var maintenanceDraw: OneShotPreDrawListener? = null
    private val resumeFirewallRecheck = com.aistra.hail.app.ResumeFirewallRecheck()
    private var shortcutIconRepairRequested = false
    private var startupWidgetsChecked = false
    private var lastServiceState: AutoFreezeState? = null

    private fun scheduleFreezeFirewallReconcile(packages: Set<String>? = null) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return
        if (com.aistra.hail.firewall.utils.FreezeFirewall.tracked(app).isEmpty()) return
        firewallReconcileRequests.request(packages)
        if (firewallReconcile?.isActive == true) return
        firewallReconcile = appScope.launch {
            do {
                // This scan covers events received during the debounce window. Only events
                // arriving after consumption can require a trailing scan.
                val request = firewallReconcileRequests.awaitBatch() ?: break
                try {
                    var retry = AppManager.reconcileFreezeFirewall(request.packages)?.retryable.orEmpty()
                    // Transient readback failures receive bounded, scoped retries. This is
                    // event-driven recovery, not permanent polling or a full rule replay.
                    for (backoff in listOf(250L, 1_000L, 3_000L)) {
                        if (retry.isEmpty()) break
                        kotlinx.coroutines.delay(backoff)
                        retry = AppManager.reconcileFreezeFirewall(retry, includePending = false)?.retryable.orEmpty()
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    HLog.e(e)
                }
                // A package/backend event during reconciliation must not be discarded.
            } while (firewallReconcileRequests.hasPending())
        }
    }

    /** Recheck existing manual and freeze-owned intentions without creating any new policy. */
    fun recheckSavedProtection() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R)
            com.aistra.hail.firewall.utils.FreezeFirewall.invalidateUnsupportedAcquisitions()
        scheduleFreezeFirewallReconcile()
        com.aistra.hail.firewall.privacy.FirewallPrivacy.requestRestoration(this)
        PrivacyRuntime.requestRecovery(this)
    }

    fun exportDebugLog(uri: Uri, powerOnly: Boolean = false) {
        appScope.launch {
            try {
                if (powerOnly) DecisionLog.exportPreviewPower(uri) else DecisionLog.export(uri)
                HUI.showToast(R.string.debug_export_saved)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                HLog.e(e)
                HUI.showToast(R.string.debug_export_failed)
            }
        }
    }

    fun clearRecentShortcuts() {
        appScope.launch(shortcutDispatcher) { runCatching(HShortcuts::removeRecentApps).onFailure(HLog::e) }
    }

    /** Queue restoration until Home has drawn; shortcut launches do not scan unrelated launcher records. */
    fun repairShortcutIconsOnce() {
        shortcutIconRepairRequested = true
    }

    private fun scheduleMaintenanceAfterDraw(activity: Activity) {
        if (activity !is com.aistra.hail.ui.main.MainActivity || shortcutIconRepair?.isActive == true) return
        val view = activity.window.decorView
        maintenanceDraw?.removeListener()
        maintenanceDraw = OneShotPreDrawListener.add(view) {
            maintenanceDraw = null
            // Post after this traversal so maintenance cannot compete with the first usable frame.
            view.post {
                if (!activity.isFinishing && !activity.isDestroyed && view.isAttachedToWindow) runDeferredMaintenance()
            }
        }
    }

    private fun runDeferredMaintenance() {
        TrackerRuntime.onForeground(this)
        if (shortcutIconRepair?.isActive == true) return
        val repairIcons = shortcutIconRepairRequested
        shortcutIconRepairRequested = false
        shortcutIconRepair = appScope.launch(shortcutDispatcher) {
            try {
                val prefs = androidx.preference.PreferenceManager.getDefaultSharedPreferences(app)
                if (!prefs.getBoolean("recent_shortcuts_migrated", false) &&
                    (HailData.recentShortcuts || HShortcuts.removeRecentApps())) {
                    prefs.edit().putBoolean("recent_shortcuts_migrated", true).apply()
                }
                HShortcuts.refreshPinnedAppShortcutsIfNeeded()
                if (!startupWidgetsChecked) {
                    HomeSurfaceRefresh.schedule(app)
                    startupWidgetsChecked = true
                }
                if (!HTarget.O || !repairIcons) return@launch
                val marker = File(noBackupFilesDir, if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R)
                    "shortcut-icons-restored-uri-v2" else "shortcut-icons-restored-v1")
                // Do not mark an empty list: Android or the launcher may restore its pins later.
                if (!marker.exists() && HShortcuts.pinnedIds().isNotEmpty() &&
                    HShortcuts.refreshPinnedAppShortcuts(regenerateIcons = true)) {
                    marker.writeText("complete\n")
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                HLog.e(error)
                // A limited/partial update remains retryable on the next foreground visit.
            }
        }
    }

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        AppIconCache.trimMemory(level)
    }

    private val nativeRecoveryObservers = mutableMapOf<String, Job>()

    /** Recovery may finish after the transparent activity is destroyed. Observe only the
     * requested package for a bounded interval; never start a backend or network connection. */
    fun observeNativeRebootRecovery(pkg: String) {
        if (nativeRecoveryObservers[pkg]?.isActive == true) return
        nativeRecoveryObservers[pkg] = appScope.launch {
            try {
                repeat(60) {
                    delay(250)
                    val recovered = withContext(Dispatchers.IO) {
                        val info = HPackages.getApplicationInfoOrNull(pkg, HPackages.INSTALLED_FOR_USER)
                        info != null && info.enabled && !HPackages.isHidden(info) &&
                            info.flags and android.content.pm.ApplicationInfo.FLAG_SUSPENDED == 0
                    }
                    if (recovered && AppManager.confirmNativeRecovery(pkg)) {
                        BatterySaverRuntime.onLaunch(pkg)
                        AppManager.backendChanged()
                        scheduleFreezeFirewallReconcile(setOf(pkg))
                        setAutoFreezeService()
                        return@launch
                    }
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                HLog.e(error)
            } finally {
                nativeRecoveryObservers.remove(pkg)
            }
        }
    }

    fun recordLaunch(pkg: String) {
        BatterySaverRuntime.onLaunch(pkg)
        // Readback runs off the launch path. It never changes access or network policy.
        com.aistra.hail.firewall.privacy.FirewallPrivacy.onAppLaunched(this, pkg)
        if (HailData.recentShortcuts && !HailData.biometricLogin) appScope.launch(shortcutDispatcher) {
            runCatching { HShortcuts.addDynamicShortcut(pkg) }.onFailure { HLog.e(it) }
        }
        setAutoFreezeService()
    }

    fun setAutoFreezeService(autoFreezeAfterLock: Boolean = HailData.autoFreezeAfterLock, context: Context = app) {
        appScope.launch {
            serviceUpdate?.cancel()
            serviceUpdate = launch update@{
                val privacyScreenOff = Build.VERSION.SDK_INT >= 30 && PrivacyRuntime.settings(app).lockdownOnScreenOff
                val candidates = if (autoFreezeAfterLock) HailData.checkedList.filter {
                    !it.whitelisted && it.packageName != packageName
                }.map { it.packageName } else emptyList()
                val whitelisted = autoFreezeAfterLock && HailData.checkedList.any { it.whitelisted }
                val mode = HailData.workingMode
                val start = privacyScreenOff || (candidates.isNotEmpty() && withContext(autoFreezeScanDispatcher) {
                    candidates.any { pkg ->
                        ensureActive()
                        HPackages.getApplicationInfoOrNull(pkg, HPackages.INSTALLED_FOR_USER)?.let {
                        // Android clears force-stop on an external launch without a package-state broadcast.
                        // Keep the event receiver while stop-mode automation has installed candidates,
                        // otherwise completing the first cycle disables observation of the next lock.
                        mode.endsWith(HailData.STOP) ||
                        (mode.endsWith(HailData.DISABLE) && it.flags and android.content.pm.ApplicationInfo.FLAG_STOPPED == 0) ||
                            !AppManager.isAppFrozen(it, mode)
                    } == true }
                })
                val desired = AutoFreezeState.resolve(start, whitelisted, HailData.skipNotifyingApp)
                if (desired == lastServiceState) return@update
                val intent = Intent(app, AutoFreezeService::class.java)
                try {
                    if (desired.foreground) {
                        setAutoFreezeServiceEnabled(true)
                        ContextCompat.startForegroundService(context, intent)
                    } else {
                        stopService(intent)
                        AutoFreezeService.removeForegroundNotification()
                        setAutoFreezeServiceEnabled(desired.componentEnabled)
                    }
                    lastServiceState = desired
                } catch (e: RuntimeException) {
                    lastServiceState = null
                    HLog.e(e)
                }
            }
        }
    }

    internal fun onAutoFreezeServiceDestroyed() {
        if (lastServiceState?.foreground == true) lastServiceState = null
    }

    fun setAutoFreezeServiceEnabled(enabled: Boolean) {
        val component = ComponentName(app, AutoFreezeService::class.java)
        val desired = if (enabled) PackageManager.COMPONENT_ENABLED_STATE_ENABLED else PackageManager.COMPONENT_ENABLED_STATE_DISABLED
        if (packageManager.getComponentEnabledSetting(component) != desired) {
            packageManager.setComponentEnabledSetting(component, desired, PackageManager.DONT_KILL_APP)
            lastServiceState = null
        }
    }

    @Suppress("UNUSED_PARAMETER")
    fun setAppTheme(theme: String) {
        if (HTarget.S) getSystemService<UiModeManager>()!!.setApplicationNightMode(UiModeManager.MODE_NIGHT_YES)
        AppCompatDelegate.setDefaultNightMode(AppCompatDelegate.MODE_NIGHT_YES)
    }


    companion object {
        lateinit var app: HailApp private set
    }
}
