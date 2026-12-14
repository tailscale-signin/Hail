package com.aistra.hail.firewall

import android.app.Activity
import android.app.Application
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.util.Log
import androidx.core.content.ContextCompat
import com.aistra.hail.firewall.receivers.FirewallControlReceiver
import com.aistra.hail.firewall.shizuku.ShizukuShellExecutor
import com.aistra.hail.firewall.ui.MainActivity
import com.aistra.hail.firewall.ui.FirewallOperations
import com.aistra.hail.firewall.services.FirewallControlService
import com.aistra.hail.firewall.services.ForegroundDetectionService
import com.aistra.hail.firewall.utils.FirewallControlRequests
import com.aistra.hail.firewall.utils.FirewallUtils
import com.aistra.hail.firewall.utils.FirewallReconciler
import com.aistra.hail.firewall.utils.ManualFirewallState
import com.aistra.hail.firewall.privacy.PrivacyEnforcementCoordinator
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import com.aistra.hail.firewall.shizuku.FirewallShizukuConnection
import com.aistra.hail.firewall.privacy.FirewallPrivacy
import com.aistra.hail.firewall.utils.AppIds
import com.aistra.hail.firewall.utils.AppKey
import com.aistra.hail.firewall.utils.TimedFirewallPauses

/** Hosts the firewall without replacing Hail's Application, theme, or freeze lifecycle. */
object FirewallRuntime {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    @Volatile private var initialized = false
    @Volatile private var startedActivities = 0

    @Synchronized fun initialize(app: Application) {
        if (initialized || Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return
        val prefs = app.getSharedPreferences(MainActivity.PREF_NAME, Context.MODE_PRIVATE)
        WorkingMode.migrateRemovedBackend(prefs)
        initialized = true
        com.aistra.hail.firewall.privacy.FirewallNotificationPrivacy.initialize(app)
        PrivacyEnforcementCoordinator.initialize(app)
        // Resolve reboot policy before any automatic callback sees a saved control. On a process
        // restart in the same boot, replay the explicit request rather than inverting a tile again.
        runCatching {
            FirewallControlRequests.prepareForBoot(app, prefs)
            if (FirewallOperations.hasPendingControls(app)) {
                FirewallControlService.start(app)
                FirewallOperations.recoverPendingControls(app)
            }
        }.onFailure { Log.w("HailFirewall", "Pending control recovery was deferred") }
        // Reuse the host connection and durable pending state across process restarts.
        FirewallReconciler.initialize(app)
        TimedFirewallPauses.requestRecovery(app)
        // External requests are opt-in; simply opening Hail never checks a remote service.
        if (!prefs.contains(MainActivity.KEY_AUTO_CHECK_UPDATES)) {
            prefs.edit().putBoolean(MainActivity.KEY_AUTO_CHECK_UPDATES, false).apply()
        }
        app.registerActivityLifecycleCallbacks(object : Application.ActivityLifecycleCallbacks {
            override fun onActivityStarted(activity: Activity) { startedActivities++ }
            override fun onActivityStopped(activity: Activity) { startedActivities = (startedActivities - 1).coerceAtLeast(0) }
            override fun onActivityCreated(activity: Activity, state: Bundle?) = Unit
            override fun onActivityResumed(activity: Activity) {
                FirewallReconciler.request(app)
                TimedFirewallPauses.requestRecovery(app)
                PrivacyEnforcementCoordinator.requestRecovery(app)
                FirewallPrivacy.onForegroundTask(app, AppKey.of(app.applicationInfo.uid / AppIds.PER_USER_RANGE, app.packageName))
                ForegroundDetectionService.sync(app)
            }
            override fun onActivityPaused(activity: Activity) = Unit
            override fun onActivitySaveInstanceState(activity: Activity, state: Bundle) = Unit
            override fun onActivityDestroyed(activity: Activity) = Unit
        })
        ContextCompat.registerReceiver(app, object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                val pkg = intent.data?.schemeSpecificPart ?: return
                val returned = when (intent.action) {
                    Intent.ACTION_PACKAGE_CHANGED -> intent.getStringArrayExtra(Intent.EXTRA_CHANGED_COMPONENT_NAME_LIST)?.contains(pkg) == true
                    else -> !intent.getBooleanExtra(Intent.EXTRA_REPLACING, false)
                }
                if (returned) {
                    TimedFirewallPauses.requestRecovery(context)
                    PrivacyEnforcementCoordinator.invalidate()
                    FirewallUtils.reapply(context, prefs, pkg)
                    PrivacyEnforcementCoordinator.requestRecovery(context)
                }
            }
        }, IntentFilter(Intent.ACTION_PACKAGE_ADDED).apply {
            addAction(Intent.ACTION_PACKAGE_CHANGED)
            addDataScheme("package")
        }, ContextCompat.RECEIVER_NOT_EXPORTED)
        scope.launch {
            FirewallShizukuConnection.states().collect { state ->
                if (state.ready) runCatching {
                    TimedFirewallPauses.requestRecovery(app)
                    enableIfRequested(app)
                    ForegroundDetectionService.sync(app)
                }
                    .onFailure { Log.w("HailFirewall", "Shizuku restart check failed", it) }
            }
        }
    }

    private suspend fun enableIfRequested(context: Context) {
        val prefs = context.getSharedPreferences(MainActivity.PREF_NAME, Context.MODE_PRIVATE)
        if (WorkingMode.of(context) != WorkingMode.SHIZUKU ||
            !ManualFirewallState.intent(prefs) ||
            !prefs.getBoolean(MainActivity.KEY_AUTO_ENABLE_ON_SHIZUKU_START, false) ||
            !FirewallShizukuConnection.refresh().ready) return
        val pid = ShizukuShellExecutor().exec("echo \$PPID").stdout.trim()
        if (pid.isEmpty()) return
        val serverId = "${Settings.Global.getInt(context.contentResolver, Settings.Global.BOOT_COUNT, 0)}:$pid"
        if (prefs.getString(MainActivity.KEY_SHIZUKU_SERVER_ID, null) == serverId) return
        // Record an actual attempt, so a denied/transient connection remains retryable.
        if (startedActivities > 0 || FirewallUtils.loadFirewallEnabled(prefs)) return
        prefs.edit().putString(MainActivity.KEY_SHIZUKU_SERVER_ID, serverId).apply()
        context.sendBroadcast(Intent(context, FirewallControlReceiver::class.java).apply {
            action = MainActivity.ACTION_FIREWALL_CONTROL
            putExtra(MainActivity.EXTRA_FIREWALL_ENABLED, true)
            putExtra(FirewallControlReceiver.EXTRA_AUTOMATION_EVENT, true)
        })
    }
}
