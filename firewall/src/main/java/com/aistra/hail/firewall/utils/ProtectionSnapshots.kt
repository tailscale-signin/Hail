package com.aistra.hail.firewall.utils

import android.content.Context
import android.os.SystemClock
import android.provider.Settings
import com.aistra.hail.firewall.firewall.FirewallTargets
import com.aistra.hail.firewall.FirewallMode
import com.aistra.hail.firewall.WorkingMode
import com.aistra.hail.firewall.firewall.PerUidFirewall
import com.aistra.hail.firewall.privacy.PrivacyEnforcementCoordinator
import com.aistra.hail.firewall.services.ForegroundDetectionService
import com.aistra.hail.firewall.ui.MainActivity
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/** One immutable view of the existing ownership ledgers. Capturing it performs no privileged IPC. */
object ProtectionSnapshots {
    /** Best-effort saved receipt for synchronous diagnostics. Never use this alone to authorize a mutation. */
    fun saved(context: Context): ProtectionSnapshot = captureLocked(context)

    suspend fun capture(context: Context): ProtectionSnapshot = withContext(Dispatchers.IO) {
        FirewallUtils.stateLock.withLock { captureLocked(context) }
    }

    internal fun captureLocked(context: Context): ProtectionSnapshot {
        val prefs = context.getSharedPreferences(MainActivity.PREF_NAME, Context.MODE_PRIVATE)
        val boot = Settings.Global.getInt(context.contentResolver, Settings.Global.BOOT_COUNT, -1)
        val now = SystemClock.elapsedRealtime()
        val manualIntent = ManualFirewallState.intent(prefs)
        val selected = FirewallUtils.loadSelectedApps(context, prefs).toSet()
        val appModes = FirewallTargets.parseAppModes(prefs.getString(MainActivity.KEY_APP_MODES, "{}"))
        val mode = FirewallUtils.firewallMode(prefs)
        val pauses = runCatching { TimedFirewallPauses.records(prefs) }.getOrDefault(emptyMap())
        val manual = if (manualIntent) ManualFirewallState.requestedKeys(prefs) + pauses.keys +
            (if (mode == FirewallMode.WHITELIST) emptySet() else selected) else emptySet()
        val automatic = FreezeFirewall.tracked(context)
        val automaticRevision = FreezeFirewall.automaticRevision(prefs)
        val lockdown = PrivacyEnforcementCoordinator.trackedLockdownKeys(context)
        val manualPendingAllows = ManualFirewallState.pendingAllows(prefs)
        val pendingAllows = manualPendingAllows + FreezeFirewall.pendingReleaseKeys(prefs) +
            (lockdown - PrivacyEnforcementCoordinator.lockdownKeys(context))
        val pending = ManualFirewallState.pendingBlocks(prefs) + pendingAllows + ManualFirewallState.pendingScopes(prefs) +
            FreezeFirewall.retryKeys(context) + pauses.filterValues {
                it.phase != TimedFirewallPausePolicy.Phase.PAUSED || it.expired(boot, now)
            }.keys
        val active = FreezeFirewall.activeKeys(context)
        val temporary = prefs.getStringSet(ForegroundDetectionService.KEY_TEMPORARY_PACKAGES, emptySet()).orEmpty().toSet()
        val errors = mergeCategories(ManualFirewallState.failureCategories(prefs), FreezeFirewall.failureCategories(prefs))
        val metered = prefs.getStringSet(MainActivity.KEY_MOBILE_ONLY_APPS, emptySet()).orEmpty().toSet()
        val perCopy = MultiUserApps.isEnabled(context)
        val backend = WorkingMode.of(context).name
        val keys = manual + automatic + lockdown + active + pending + temporary + selected + appModes.keys + metered + pauses.keys
        val targets = keys.sorted().associateWith { key ->
            val owners = buildSet {
                if (key in manual || key in pauses || key in manualPendingAllows) add(ProtectionOwner.MANUAL)
                if (key in automatic) add(ProtectionOwner.AUTOMATIC)
                if (key in lockdown) add(ProtectionOwner.LOCKDOWN)
            }
            val pause = pauses[key]
            val isMetered = FirewallTargets.isMobileOnly(metered, key, perCopy)
            ProtectionStateModel.target(key, owners, key in active, key in pending, key in pendingAllows,
                key in temporary || pause?.phase == TimedFirewallPausePolicy.Phase.PAUSED, errors[key].orEmpty(), isMetered)
                .copy(policyRevision = ProtectionPolicyRevision.of(key, key in selected, manualIntent, mode.name,
                    appModes[key] ?: FirewallTargets.APP_MODE_INHERIT, isMetered, backend, perCopy, owners,
                    automaticRevision, pause?.let { "${it.createdElapsed}:${it.expiresElapsed}:${it.phase}" }),
                    manualPaused = pause != null, pauseRestorePending = pause != null &&
                        (pause.phase != TimedFirewallPausePolicy.Phase.PAUSED || pause.expired(boot, now)))
        }
        val raw = buildString {
            append(boot).append('|').append(manualIntent).append('|').append(ManualFirewallState.protection(prefs))
            append('|').append(ManualFirewallState.pendingChain(prefs))
            targets.forEach { (key, value) ->
                append('|').append(key).append(':').append(value.state).append(':').append(value.pendingRelease)
                append(':').append(value.networkScope).append(':').append(value.owners.sortedBy { it.name })
                append(':').append(value.failureCategories.sorted())
                append(':').append(value.policyRevision)
            }
        }
        val revision = ProtectionPolicyRevision.hash(raw)
        val history = ManualFirewallState.diagnosticHistory(prefs, boot, now)
        val manualState = if (manualIntent && (boot < 0 || prefs.getInt(ManualFirewallState.KEY_BOOT, -2) != boot))
            FirewallProtectionState.RECOVERING else ManualFirewallState.protection(prefs)
        // A manual operation timestamp is not the verification time of every automatic owner.
        return ProtectionSnapshot(revision, now, boot, manualIntent, manualState, targets,
            ManualFirewallState.pendingChain(prefs).isNotEmpty(), evidenceAgeMs = null, lastManualOperationAgeMs = history.ageMs)
    }

    data class Details(val snapshot: ProtectionSnapshot, val target: ProtectionTarget,
        val siblings: Map<String, ProtectionTarget>, val uid: Int?)

    /** Resolve shared identity only when details are requested; never mutate or infer it from a label. */
    suspend fun details(context: Context, key: String): Details = withContext(Dispatchers.IO) {
        // Identity reads are display evidence, not mutation authority. A slow remote
        // lookup must not hold the global policy lock and stall unrelated actions.
        val uid = PerUidFirewall.resolveUidChecked(context, key)
        val aliases = if (uid == null) emptyList() else PerUidFirewall.foregroundGroup(context, uid)
        val snapshot = capture(context)
        Details(snapshot, snapshot.target(key), aliases.filter { it != key }.associateWith(snapshot::target), uid)
    }

    private fun mergeCategories(first: Map<String, Set<String>>, second: Map<String, Set<String>>) =
        (first.keys + second.keys).associateWith { first[it].orEmpty() + second[it].orEmpty() }
}
