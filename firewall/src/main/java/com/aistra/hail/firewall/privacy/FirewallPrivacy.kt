package com.aistra.hail.firewall.privacy

import android.app.KeyguardManager
import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Build
import android.os.PowerManager
import android.os.SystemClock
import android.widget.Toast
import com.aistra.hail.firewall.R
import com.aistra.hail.firewall.WorkingMode
import com.aistra.hail.firewall.firewall.ForegroundTaskProbe
import com.aistra.hail.firewall.firewall.ForegroundTaskWatcher
import com.aistra.hail.firewall.firewall.FirewallTargets
import com.aistra.hail.firewall.firewall.PerUidFirewall
import com.aistra.hail.firewall.services.ForegroundDetectionService
import com.aistra.hail.firewall.ui.MainActivity
import com.aistra.hail.firewall.utils.AppIds
import com.aistra.hail.firewall.utils.AppKey
import com.aistra.hail.firewall.utils.FirewallReconciler
import com.aistra.hail.firewall.utils.FirewallUtils
import com.aistra.hail.firewall.utils.FreezeFirewall
import com.aistra.hail.firewall.utils.ManualFirewallState
import com.aistra.hail.firewall.utils.MultiUserApps
import com.aistra.hail.firewall.vpn.FirewallVpnService
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

enum class FirewallToastCoverage { DISABLED, HAIL_LAUNCHES_ONLY, OBSERVED_LAUNCHES }

data class FirewallPrivacySnapshot(
    val supported: Boolean,
    val launchToastEnabled: Boolean,
    val toastCoverage: FirewallToastCoverage,
    val manualRequested: Boolean = false,
    /** Last verified in the current boot; a toast always performs fresh readback. */
    val knownVerifiedBlocks: Int = 0,
    val pendingRestorations: Int = 0,
    val automaticRestorationSupported: Boolean = false,
    val automaticRestorationEnabled: Boolean = false,
    val restoring: Boolean = false,
    val frozenAppRules: Int = 0
)

/** Privacy UI bridge. No permission, app-op or secure-setting mutation is exposed here. */
object FirewallPrivacy {
    const val KEY_LAUNCH_TOAST = "privacy_firewall_launch_toast"
    internal const val KEY_RESTORE_VPN = "privacy_restore_vpn_after_boot"
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val launches = FirewallLaunchPolicy()
    private data class Observation(val context: Context, val ticket: FirewallLaunchPolicy.Ticket,
        val trustedLaunchUntil: Long = -1L)
    private val observations = Channel<Observation>(Channel.CONFLATED)

    init {
        scope.launch {
            for (observation in observations) {
                try { withTimeoutOrNull(2_000L) { showIfProtected(observation) } }
                catch (cancelled: CancellationException) { throw cancelled }
                catch (_: Exception) { /* Missing evidence suppresses the toast; no history is logged. */ }
            }
        }
    }

    private fun prefs(context: Context) =
        context.getSharedPreferences(MainActivity.PREF_NAME, Context.MODE_PRIVATE)

    fun launchToastEnabled(context: Context): Boolean = prefs(context).getBoolean(KEY_LAUNCH_TOAST, true)

    fun setLaunchToastEnabled(context: Context, enabled: Boolean) {
        prefs(context).edit().putBoolean(KEY_LAUNCH_TOAST, enabled).apply()
        if (!enabled) launches.reset()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) ForegroundDetectionService.sync(context)
    }

    fun snapshot(context: Context): FirewallPrivacySnapshot {
        val enabled = launchToastEnabled(context)
        val supported = Build.VERSION.SDK_INT >= Build.VERSION_CODES.R
        if (!supported) return FirewallPrivacySnapshot(false, enabled, FirewallToastCoverage.DISABLED)
        val prefs = prefs(context)
        val verified = FreezeFirewall.activeKeys(context)
        val mode = WorkingMode.of(context)
        val pending = ManualFirewallState.pendingBlocks(prefs) + ManualFirewallState.pendingAllows(prefs) +
            FreezeFirewall.retryKeys(context)
        return FirewallPrivacySnapshot(
            supported = true,
            launchToastEnabled = enabled,
            toastCoverage = when {
                !enabled -> FirewallToastCoverage.DISABLED
                ForegroundTaskWatcher.isActive -> FirewallToastCoverage.OBSERVED_LAUNCHES
                else -> FirewallToastCoverage.HAIL_LAUNCHES_ONLY
            },
            manualRequested = ManualFirewallState.intent(prefs),
            knownVerifiedBlocks = verified.size,
            pendingRestorations = pending.size + if (ManualFirewallState.pendingChain(prefs).isNotEmpty()) 1 else 0,
            automaticRestorationSupported = mode != WorkingMode.LADB,
            automaticRestorationEnabled = ManualFirewallState.autoStartAllowed(context, prefs),
            restoring = FirewallReconciler.isRunning || prefs.getBoolean(ManualFirewallState.KEY_RECONCILING, false),
            frozenAppRules = FreezeFirewall.owners(context).size
        )
    }

    /** Changes only Hail's saved reboot preference. Existing explicit Off always wins. */
    fun setAutomaticRestorationEnabled(context: Context, enabled: Boolean): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return false
        val key = when (WorkingMode.of(context)) {
            WorkingMode.SHIZUKU -> MainActivity.KEY_AUTO_ENABLE_ON_SHIZUKU_START
            WorkingMode.ROOT -> MainActivity.KEY_APPLY_ROOT_RULES_AFTER_REBOOT
            WorkingMode.VPN -> KEY_RESTORE_VPN
            WorkingMode.LADB -> return false
        }
        prefs(context).edit().putBoolean(key, enabled).apply()
        return true
    }

    /** Retry already authorized debt only; this cannot enable a stopped firewall or add targets. */
    fun requestRestoration(context: Context) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return
        val app = context.applicationContext
        scope.launch {
            try { FirewallUtils.reconcileResult(app, prefs(app)) }
            catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { /* The existing durable ledger retains incomplete recovery. */ }
        }
    }

    /** Call after startActivity succeeds; never waits for readback on the app launch path. */
    fun onAppLaunched(context: Context, packageName: String) {
        if (!packageName.matches(Regex("[A-Za-z_][A-Za-z0-9_]*(\\.[A-Za-z_][A-Za-z0-9_]*)+"))) return
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R || !launchToastEnabled(context)) return
        val app = context.applicationContext
        val key = AppKey.of(app.applicationInfo.uid / AppIds.PER_USER_RANGE, packageName)
        val ticket = launches.launched(key)
        val until = SystemClock.elapsedRealtime() + 1_500L
        scope.launch {
            // One deferred observation lets Android complete the launch. It is not a polling loop.
            delay(250)
            if (launches.isCurrent(ticket)) observations.trySend(Observation(app, ticket, until))
        }
    }

    internal fun onForegroundTask(context: Context, key: String?) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return
        val ticket = launches.observe(key) ?: return
        if (launchToastEnabled(context)) observations.trySend(Observation(context.applicationContext, ticket))
    }

    internal fun observerRequested(context: Context): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return false
        val prefs = prefs(context)
        return FirewallLaunchPolicy.observeExternal(launchToastEnabled(context),
            ManualFirewallState.intent(prefs), FirewallUtils.loadFirewallEnabled(prefs),
            FreezeFirewall.activeKeys(context).isNotEmpty())
    }

    private fun unlocked(context: Context): Boolean =
        context.getSystemService(PowerManager::class.java)?.isInteractive == true &&
            context.getSystemService(KeyguardManager::class.java)?.isKeyguardLocked == false

    private fun scopeIsEffective(context: Context, key: String): Boolean {
        // VPN membership already reflects its transport-based scope. UID rules use metering.
        if (WorkingMode.of(context) == WorkingMode.VPN) return FirewallVpnService.isCurrentlyBlocking(key)
        val meteredOnly = FirewallTargets.isMobileOnly(PerUidFirewall.mobileOnlyKeys(context), key,
            MultiUserApps.isEnabled(context))
        val wifiOnly = key in PerUidFirewall.wifiOnlyKeys(context)
        if (!meteredOnly && !wifiOnly) return true
        val network = context.getSystemService(ConnectivityManager::class.java) ?: return false
        val current = network.activeNetwork ?: return false
        val capabilities = network.getNetworkCapabilities(current) ?: return false
        return if (meteredOnly) network.isActiveNetworkMetered
            else capabilities.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)
    }

    private suspend fun showIfProtected(observation: Observation) {
        val (context, ticket) = observation
        if (!launches.isCurrent(ticket) || !launchToastEnabled(context) || !unlocked(context)) return
        val verified = FirewallUtils.stateLock.withLock {
            val candidate = ticket.key in FreezeFirewall.activeKeys(context)
            if (!candidate || !launches.isCurrent(ticket) || !scopeIsEffective(context, ticket.key)) return@withLock false
            if (WorkingMode.of(context) == WorkingMode.VPN) FirewallVpnService.isCurrentlyBlocking(ticket.key)
            else PerUidFirewall.verifyOwnedRules(context, listOf(ticket.key)).singleOrNull()?.success == true
        }
        if (!verified || !launches.isCurrent(ticket)) return
        // A task callback can arrive after the user already switched away. Read once, never poll.
        val foreground = ForegroundTaskProbe.query(context)
        withContext(Dispatchers.Main.immediate) {
            val now = SystemClock.elapsedRealtime()
            // A successful user-requested Hail launch is usable when the backend cannot
            // inspect tasks (for example VPN alone). Its evidence expires quickly and any
            // observed switch away invalidates the ticket. External events require readback.
            val matching = foreground == ticket.key || (foreground == null &&
                observation.trustedLaunchUntil >= 0 && now <= observation.trustedLaunchUntil)
            if (FirewallLaunchPolicy.mayShow(launchToastEnabled(context), launches.isCurrent(ticket),
                    ticket.key in FreezeFirewall.activeKeys(context) && scopeIsEffective(context, ticket.key), verified,
                    matching, unlocked(context)) && launches.takeForDisplay(ticket, now)) {
                Toast.makeText(context, R.string.hail_fw_privacy_launch_toast, Toast.LENGTH_SHORT).show()
            }
        }
    }
}
