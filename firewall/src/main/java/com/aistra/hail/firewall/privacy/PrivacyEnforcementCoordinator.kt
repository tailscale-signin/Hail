package com.aistra.hail.firewall.privacy

import android.content.Context
import android.content.SharedPreferences
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.os.Build
import android.os.SystemClock
import com.aistra.hail.firewall.firewall.FirewallTargets
import com.aistra.hail.firewall.firewall.ForegroundTaskProbe
import com.aistra.hail.firewall.firewall.PerUidFirewall
import com.aistra.hail.firewall.receivers.ScreenLockModeReceiver
import com.aistra.hail.firewall.shizuku.FirewallShizukuConnection
import com.aistra.hail.firewall.ui.MainActivity
import com.aistra.hail.firewall.utils.AppIds
import com.aistra.hail.firewall.utils.AppKey
import com.aistra.hail.firewall.utils.FirewallControlRequests
import com.aistra.hail.firewall.utils.FirewallUtils
import com.aistra.hail.firewall.utils.FreezeFirewall
import com.aistra.hail.firewall.utils.ManualFirewallState
import com.aistra.hail.firewall.utils.MultiUserApps
import com.aistra.hail.firewall.utils.ShizukuPackageResolver
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.util.concurrent.atomic.AtomicLong

/** Typed enforcement of existing choices, with no installed-app or permission auditor. */
object PrivacyEnforcementCoordinator {
    const val KEY_LAUNCH_GUARD = "privacy_launch_guard"
    const val KEY_STRICT_LAUNCH = "privacy_strict_launch"
    private const val KEY_LOCKDOWN = "privacy_lockdown_network_v3"
    private const val KEY_RELEASING = "privacy_lockdown_releasing_v3"
    private const val KEY_UIDS = "privacy_lockdown_uids_v3"
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val generation = AtomicLong()
    private val events = MutableSharedFlow<Unit>(extraBufferCapacity = 1)
    val changes = events.asSharedFlow()
    @Volatile private var initialized = false
    @Volatile private var evidence: ProtectionSnapshot? = null
    @Volatile private var evidenceGeneration = -1L
    @Volatile private var verifiedLockdown = emptyMap<String, Long>()
    private var recovery: Job? = null
    private var preferenceListener: SharedPreferences.OnSharedPreferenceChangeListener? = null

    private fun prefs(context: Context) = context.getSharedPreferences(MainActivity.PREF_NAME, Context.MODE_PRIVATE)
    fun lockdownKeys(context: Context): Set<String> = prefs(context).getStringSet(KEY_LOCKDOWN, emptySet()).orEmpty().toSet()
    private fun releasing(context: Context): Set<String> = prefs(context).getStringSet(KEY_RELEASING, emptySet()).orEmpty().toSet()
    fun trackedLockdownKeys(context: Context): Set<String> = lockdownKeys(context) + releasing(context)
    fun verifiedLockdownKeys(context: Context): Set<String> {
        val now = SystemClock.elapsedRealtime()
        return verifiedLockdown.filterValues { PrivacyEnforcementPolicy.evidenceCurrent(it, now, true) }
            .keys.intersect(lockdownKeys(context))
    }
    private fun recordLockdownEvidence(keys: Set<String>, replace: Boolean = true) {
        val now = SystemClock.elapsedRealtime()
        verifiedLockdown = (if (replace) emptyMap() else
            verifiedLockdown.filterValues { PrivacyEnforcementPolicy.evidenceCurrent(it, now, true) }) +
            keys.associateWith { now }
    }
    private fun uidMap(context: Context): JSONObject = runCatching { JSONObject(prefs(context).getString(KEY_UIDS, "{}") ?: "{}") }.getOrDefault(JSONObject())
    fun invalidateEvidence() { generation.incrementAndGet(); evidence = null; events.tryEmit(Unit) }
    fun invalidate() { verifiedLockdown = emptyMap(); invalidateEvidence() }

    @Synchronized fun initialize(context: Context) {
        if (initialized || Build.VERSION.SDK_INT < 30) return
        initialized = true
        val app = context.applicationContext
        preferenceListener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
            if (key in setOf(KEY_LOCKDOWN, KEY_RELEASING, KEY_UIDS, KEY_LAUNCH_GUARD, KEY_STRICT_LAUNCH,
                    MainActivity.KEY_SELECTED_APPS, MainActivity.KEY_WORKING_MODE, MainActivity.KEY_FIREWALL_MODE,
                    MainActivity.KEY_APP_MODES, MainActivity.KEY_MOBILE_ONLY_APPS,
                    ManualFirewallState.KEY_INTENT, MainActivity.KEY_FIREWALL_ENABLED)) invalidate()
        }.also { prefs(app).registerOnSharedPreferenceChangeListener(it) }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) runCatching {
            app.getSystemService(ConnectivityManager::class.java).registerDefaultNetworkCallback(object : ConnectivityManager.NetworkCallback() {
                override fun onAvailable(network: Network) { invalidate(); requestRecovery(app) }
                override fun onLost(network: Network) { invalidate() }
                override fun onCapabilitiesChanged(network: Network, capabilities: NetworkCapabilities) { invalidate() }
            })
        }.onFailure {
            android.util.Log.w("HailFirewall", "Default network monitoring unavailable")
        }
        scope.launch {
            FirewallShizukuConnection.states().map { it.ready to it.generation }.distinctUntilChanged()
                .collect { (ready, _) -> invalidate(); if (ready) requestRecovery(app) }
        }
    }

    fun launchGuardEnabled(context: Context): Boolean = prefs(context).getBoolean(KEY_LAUNCH_GUARD, true)
    fun strictLaunchEnabled(context: Context): Boolean = prefs(context).getBoolean(KEY_STRICT_LAUNCH, true)

    fun setLaunchGuardEnabled(context: Context, enabled: Boolean) {
        prefs(context).edit().putBoolean(KEY_LAUNCH_GUARD, enabled).apply(); invalidate()
    }
    fun setStrictLaunch(context: Context, enabled: Boolean) {
        prefs(context).edit().putBoolean(KEY_STRICT_LAUNCH, enabled).apply(); invalidate()
    }
    fun snapshot(context: Context): ProtectionSnapshot {
        val p = prefs(context)
        val guard = p.getBoolean(KEY_LAUNCH_GUARD, true)
        val strict = p.getBoolean(KEY_STRICT_LAUNCH, true)
        val cached = evidence
        if (cached != null && PrivacyEnforcementPolicy.evidenceCurrent(cached.checkedAtElapsedRealtime ?: -1,
                SystemClock.elapsedRealtime(), evidenceGeneration == generation.get()))
            return cached.copy(launchGuardEnabled = guard, strictLaunch = strict, lockdownCount = lockdownKeys(context).size)
        return ProtectionSnapshot(launchGuardEnabled = guard, strictLaunch = strict,
            pendingCount = pendingCount(context), lockdownCount = lockdownKeys(context).size)
    }
    private fun pendingCount(context: Context): Int {
        val p = prefs(context)
        return (ManualFirewallState.pendingBlocks(p) + ManualFirewallState.pendingAllows(p) +
            FreezeFirewall.retryKeys(context) + releasing(context)).size + if (ManualFirewallState.pendingChain(p).isNotEmpty()) 1 else 0
    }

    /** Verification only: no permission enumeration and no hidden repairs. */
    suspend fun verifyNow(context: Context): ProtectionSnapshot = withContext(Dispatchers.IO) {
        FirewallUtils.stateLock.withLock {
            val stamp = generation.get()
            val foreground = if (Build.VERSION.SDK_INT >= 30)
                ForegroundTaskProbe.query(context)?.let { aliases(context, it) }.orEmpty() else emptySet()
            val requested = manualTargets(context, foreground, false) +
                FreezeFirewall.owners(context).filter { scopeEffective(context, it) } + lockdownKeys(context)
            val available = Build.VERSION.SDK_INT >= 33 && FirewallUtils.checkBackendReady(context, false)
            val outcomes = if (available) verifyLocked(context, requested) else requested.associateWith { false }
            val verified = outcomes.filterValues { it }.keys
            val pending = pendingCount(context)
            val status = PrivacyEnforcementPolicy.resultStatus(requested.size, verified.size, pending, available)
            val result = ProtectionSnapshot(status, requested.size, verified.size, requested.size - verified.size, pending,
                SystemClock.elapsedRealtime(), when (status) {
                    ProtectionStatus.INACTIVE -> "No network blocks are currently required by your selected policy."
                    ProtectionStatus.VERIFIED -> "Selected network blocks passed fresh backend readback. Local data collection is not verified."
                    ProtectionStatus.UNAVAILABLE -> "The selected backend is unavailable. Saved choices are not proof of protection."
                    else -> "Some requested blocks or recovery operations are unverified. Recheck saved protection after restoring the backend."
                }, prefs(context).getBoolean(KEY_LAUNCH_GUARD, true), prefs(context).getBoolean(KEY_STRICT_LAUNCH, true), lockdownKeys(context).size)
            if (stamp == generation.get()) {
                evidence = result; evidenceGeneration = stamp
                recordLockdownEvidence(verified.intersect(lockdownKeys(context))); events.tryEmit(Unit)
                result
            } else result.copy(status = ProtectionStatus.UNVERIFIED, verifiedCount = 0,
                detail = "Policy changed during verification. Check again.", checkedAtElapsedRealtime = null)
        }
    }

    /** Called before thaw and again immediately before startActivity by every Hail launch path. */
    suspend fun prepareLaunch(context: Context, key: String): LaunchProtectionResult = withContext(Dispatchers.IO) {
        val p = prefs(context)
        if (!p.getBoolean(KEY_LAUNCH_GUARD, true)) return@withContext LaunchProtectionResult(true, false)
        if (lockdownKeys(context).isEmpty() && (!ManualFirewallState.intent(p) || ManualFirewallState.requestedKeys(p).isEmpty()))
            return@withContext LaunchProtectionResult(true, false)
        val normalized = canonicalKey(context, key)
        val group = aliases(context, normalized)
        fun targets() = group.intersect(lockdownKeys(context) + manualTargets(context, group, true))
        var needed = emptySet<String>()
        var verified = false
        FirewallUtils.stateLock.withLock {
            needed = targets()
            if (needed.isNotEmpty()) verified = verifyLocked(context, needed).values.all { it }
            if (!verified && group.none { it in lockdownKeys(context) }) {
                repairManualOwnedLocked(context, needed) { targets() }
            }
        }
        if (needed.isEmpty()) return@withContext LaunchProtectionResult(true, false)
        if (!verified) {
            if (group.any { it in lockdownKeys(context) }) restoreLockdown(context)
            else FirewallUtils.deltaResult(context, p, needed.toList(), true, syncSelection = false, onlyIfRequested = true,
                admissionCheck = { targets().containsAll(needed) })
        }
        FirewallUtils.stateLock.withLock {
            needed = targets()
            verified = needed.isNotEmpty() && verifyLocked(context, needed).values.all { it }
            if (verified) recordLockdownEvidence(needed.intersect(lockdownKeys(context)), replace = false)
        }
        val required = needed.isNotEmpty()
        val allowed = PrivacyEnforcementPolicy.mayLaunch(required, verified, p.getBoolean(KEY_STRICT_LAUNCH, true))
        LaunchProtectionResult(allowed, verified, if (required && !verified) {
            val cause = if (!FirewallUtils.checkBackendReady(context, false)) "firewall backend is unavailable"
                else "firewall protection could not be verified"
            if (allowed) "Opening without verified protection: $cause" else "Launch stopped: $cause"
        } else null, required)
    }

    /** Commit request and original UID together before touching the backend. */
    suspend fun acquireLockdown(context: Context, keys: Set<String>): LockdownNetworkResult = withContext(Dispatchers.IO) {
        FirewallUtils.stateLock.withLock {
            val safe = linkedSetOf<String>()
            val errors = linkedMapOf<String, String>()
            val uids = uidMap(context)
            for (input in keys) {
                val key = canonicalKey(context, input)
                val uid = PerUidFirewall.resolveUidChecked(context, key)
                val group = aliases(context, key)
                if (uid == null || !AppIds.isImplicitlyBlockable(uid) || group.any {
                        AppKey.packageOf(it) == context.packageName || ShizukuPackageResolver.isShizukuPackage(context, AppKey.packageOf(it))
                    }) errors[key] = "This app cannot safely join network lockdown"
                else if (key in trackedLockdownKeys(context) && uids.optInt(key, -1) != uid)
                    errors[key] = "Installation identity changed; release the previous lockdown first"
                else { safe.add(key); uids.put(key, uid) }
            }
            if (!prefs(context).edit().putStringSet(KEY_LOCKDOWN, lockdownKeys(context) + safe)
                    .putStringSet(KEY_RELEASING, releasing(context) - safe).putString(KEY_UIDS, uids.toString()).commit())
                return@withLock LockdownNetworkResult(failed = keys.associateWith { "Could not persist lockdown intent" })
            val result = applyLockdownLocked(context, safe)
            invalidate(); recordLockdownEvidence(result.verified)
            LockdownNetworkResult(result.verified, errors + result.failed)
        }
    }

    suspend fun restoreLockdown(context: Context): LockdownNetworkResult = withContext(Dispatchers.IO) {
        val cleanup = releasing(context)
        val released = if (cleanup.isEmpty()) LockdownNetworkResult() else releaseLockdown(context, cleanup)
        FirewallUtils.stateLock.withLock {
            val result = applyLockdownLocked(context, lockdownKeys(context), repairOwned = true)
            recordLockdownEvidence(result.verified); events.tryEmit(Unit)
            LockdownNetworkResult(result.verified, released.failed + result.failed)
        }
    }
    private suspend fun applyLockdownLocked(context: Context, keys: Set<String>, repairOwned: Boolean = false): LockdownNetworkResult {
        if (keys.isEmpty()) return LockdownNetworkResult()
        if (Build.VERSION.SDK_INT < 33 || !FirewallUtils.checkBackendReady(context, false))
            return LockdownNetworkResult(failed = keys.associateWith { "Firewall backend is unavailable" })
        val uids = uidMap(context)
        val eligible = keys.filterTo(linkedSetOf()) { PerUidFirewall.resolveUidChecked(context, it) == uids.optInt(it, -1) }
        val current = verifyLocked(context, eligible)
        val missing = eligible.filter { current[it] != true }
        if (missing.isNotEmpty()) {
            if (PerUidFirewall.setChainEnabled(context, true)) {
                val expected = missing.associateWith { uids.optInt(it, -1) }
                if (repairOwned) PerUidFirewall.repairOwnedDenies(context, expected, always = true) { key ->
                    key in lockdownKeys(context) && uidMap(context).optInt(key, -1) == expected.getValue(key)
                }
                // Normal reconciliation completes interrupted journal transactions;
                // repair itself cannot create an owner or authorize a new lockdown.
                val stillRequested = missing.filter { it in lockdownKeys(context) && uidMap(context).optInt(it, -1) == expected.getValue(it) }
                PerUidFirewall.setAlwaysRules(context, stillRequested.map { it to PerUidFirewall.RULE_DENY },
                    expected)
            }
        }
        val verified = verifyLocked(context, eligible).filterValues { it }.keys
        return LockdownNetworkResult(verified, (keys - verified).associateWith {
            if (it !in eligible) "Installation identity changed; recovery did not alter a replacement app" else "Lockdown rule readback has not succeeded"
        })
    }

    /** Release this owner's all-network rules, preserving manual, scoped and freeze-owned rules. */
    suspend fun releaseLockdown(context: Context, keys: Set<String>): LockdownNetworkResult = withContext(Dispatchers.IO) {
        FirewallUtils.stateLock.withLock {
            val p = prefs(context)
            val work = keys.map { canonicalKey(context, it) }.toSet().intersect(trackedLockdownKeys(context))
            if (work.isEmpty()) return@withLock LockdownNetworkResult(verified = keys)
            if (!p.edit().putStringSet(KEY_LOCKDOWN, lockdownKeys(context) - work)
                    .putStringSet(KEY_RELEASING, releasing(context) + work).commit())
                return@withLock LockdownNetworkResult(failed = work.associateWith { "Could not persist lockdown release" })
            val released = linkedSetOf<String>()
            val failures = linkedMapOf<String, String>()
            val uids = uidMap(context)
            val manual = manualTargets(context, emptySet(), false).filterNot { mobileOnly(context, it) }.toSet()
            val frozen = FreezeFirewall.owners(context).filterNot { mobileOnly(context, it) }.toSet()
            for (key in work) {
                val expectedUid = uids.optInt(key, -1)
                val sameUid = expectedUid >= 0 && PerUidFirewall.resolveUidChecked(context, key) == expectedUid
                val group = aliases(context, key)
                if (sameUid && !PrivacyEnforcementPolicy.mayRelease(group, lockdownKeys(context), manual, frozen)) {
                    released.add(key); continue
                }
                val success = if (FirewallUtils.checkBackendReady(context, false)) {
                    if (sameUid) PerUidFirewall.setAlwaysRules(context, listOf(key to PerUidFirewall.RULE_DEFAULT),
                        mapOf(key to expectedUid)).singleOrNull()?.success == true
                    else PerUidFirewall.releaseRetiredAlwaysRule(context, key, expectedUid).success
                } else false
                if (success) released.add(key) else failures[key] = "Lockdown release awaits safe backend readback"
            }
            released.forEach { uids.remove(it) }
            if (!p.edit().putStringSet(KEY_RELEASING, releasing(context) - released).putString(KEY_UIDS, uids.toString()).commit())
                return@withLock LockdownNetworkResult(failed = work.associateWith { "Could not persist verified lockdown release" })
            invalidate()
            if (trackedLockdownKeys(context).isEmpty() && FreezeFirewall.tracked(context).isEmpty() &&
                !ManualFirewallState.intent(p) && FirewallUtils.checkBackendReady(context, false)) {
                ManualFirewallState.requestChain(p, false)
                val result = PerUidFirewall.setChainEnabledOutcome(context, false)
                if (result.success) ManualFirewallState.verifyChain(p) else {
                    ManualFirewallState.recordRetryability(p, mapOf("_chain3" to result.error))
                    failures["_chain"] = "Firewall chain cleanup remains pending"
                }
            }
            LockdownNetworkResult(released, failures)
        }
    }

    /** Bounded recovery on external events; no periodic privacy scanner or implicit On request. */
    @Synchronized fun requestRecovery(context: Context) {
        if (recovery?.isActive == true) return
        val app = context.applicationContext
        recovery = scope.launch {
            try {
                for (wait in listOf(0L, 750L, 3_000L)) {
                    if (wait > 0) delay(wait)
                    val locked = restoreLockdown(app)
                    val p = prefs(app)
                    if (ManualFirewallState.intent(p) && ManualFirewallState.autoStartAllowed(app, p) && !FirewallControlRequests.hasPendingProfile(p)) {
                        FirewallUtils.stateLock.withLock {
                            val foreground = ForegroundTaskProbe.query(app)?.let { aliases(app, it) }.orEmpty()
                            val targets = manualTargets(app, foreground, false)
                            val missing = verifyLocked(app, targets).filterValues { !it }.keys
                            if (ManualFirewallState.intent(p) && missing.isNotEmpty()) {
                                ManualFirewallState.recordRequest(p, missing, emptySet())
                                repairManualOwnedLocked(app, missing) {
                                    val currentForeground = ForegroundTaskProbe.query(app)?.let { aliases(app, it) }.orEmpty()
                                    manualTargets(app, currentForeground, false)
                                }
                            }
                        }
                        FirewallUtils.reconcileResult(app, p)
                    } else if (!ManualFirewallState.intent(p) && ManualFirewallState.pendingChain(p) == "DISABLE") {
                        FirewallUtils.reconcileResult(app, p, retryableOnly = true)
                    }
                    invalidateEvidence()
                    if (locked.failed.isEmpty() && !ManualFirewallState.hasPending(p)) break
                    if (!FirewallUtils.checkBackendReady(app, false)) break
                }
            } catch (cancelled: CancellationException) { throw cancelled
            } catch (_: Exception) { invalidate() }
        }
    }
    /** Caller holds stateLock; no ordinary enable/toggle uses this recovery exception. */
    private suspend fun repairManualOwnedLocked(context: Context, keys: Set<String>,
        currentTargets: suspend () -> Set<String>) {
        if (keys.isEmpty() || Build.VERSION.SDK_INT < 33 || !FirewallUtils.checkBackendReady(context, false)) return
        val p = prefs(context)
        val expected = keys.mapNotNull { key -> PerUidFirewall.resolveUidChecked(context, key)?.let { key to it } }.toMap()
        PerUidFirewall.repairOwnedDenies(context, expected, always = false) { key ->
            ManualFirewallState.intent(p) && !FirewallControlRequests.hasPendingProfile(p) &&
                key !in ManualFirewallState.pendingAllows(p) && key !in ManualFirewallState.pendingScopes(p) &&
                key in currentTargets() && aliases(context, key).none { it in trackedLockdownKeys(context) }
        }
    }
    private suspend fun aliases(context: Context, key: String): Set<String> = (PerUidFirewall.foregroundGroup(context, key) + key).toSet()
    private fun canonicalKey(context: Context, key: String): String =
        if (AppKey.userIdOf(key) == context.applicationInfo.uid / AppIds.PER_USER_RANGE) AppKey.packageOf(key) else AppKey.normalize(key)
    /** Caller holds stateLock. A blanket launch toast needs an all-network deny, never a metered rule. */
    internal suspend fun verifyExistingAllNetworkBlock(context: Context, key: String): Boolean {
        val normalized = canonicalKey(context, key)
        val lockdown = aliases(context, normalized).intersect(lockdownKeys(context))
        val expectedUids = if (lockdown.isEmpty()) emptyMap() else {
            val uids = uidMap(context)
            val expected = lockdown.map { uids.optInt(it, -1) }.distinct().singleOrNull() ?: return false
            if (expected < 0) return false
            mapOf(normalized to expected)
        }
        return PerUidFirewall.verifyAlwaysRules(context, listOf(normalized), expectedUids).singleOrNull()?.success == true
    }
    private suspend fun verifyLocked(context: Context, keys: Set<String>): Map<String, Boolean> {
        if (keys.isEmpty()) return emptyMap()
        val lockdown = lockdownKeys(context)
        val uids = uidMap(context)
        val stale = keys.filterTo(linkedSetOf()) { it in lockdown && PerUidFirewall.resolveUidChecked(context, it) != uids.optInt(it, -1) }
        val always = (keys - stale).filter { key -> aliases(context, key).any { it in lockdown } }
        val scoped = keys - stale - always.toSet()
        val expectedUids = always.associateWith { key ->
            aliases(context, key).intersect(lockdown).map { uids.optInt(it, -1) }.distinct().singleOrNull() ?: -1
        }
        val a = PerUidFirewall.verifyAlwaysRules(context, always, expectedUids)
        val b = PerUidFirewall.verifyOwnedRules(context, scoped.toList())
        return buildMap {
            stale.forEach { put(it, false) }
            always.forEachIndexed { index, key -> put(key, a.getOrNull(index)?.success == true) }
            scoped.forEachIndexed { index, key -> put(key, b.getOrNull(index)?.success == true) }
        }
    }
    private fun manualTargets(context: Context, foreground: Set<String>, forLaunch: Boolean): Set<String> {
        val p = prefs(context)
        if (!ManualFirewallState.intent(p) || FirewallControlRequests.hasPendingProfile(p)) return emptySet()
        val mode = FirewallUtils.firewallMode(p)
        val modes = FirewallTargets.parseAppModes(p.getString(MainActivity.KEY_APP_MODES, "{}"))
        return FirewallTargets.effectiveBlockList(mode, ManualFirewallState.requestedKeys(p).toList(),
            ScreenLockModeReceiver.isDeviceLocked(context), modes).filterTo(linkedSetOf()) { key ->
                scopeEffective(context, key) && !(FirewallTargets.isForegroundManaged(mode, modes[key] ?: 0) && (forLaunch || key in foreground))
            }
    }
    private fun mobileOnly(context: Context, key: String): Boolean =
        FirewallTargets.isMobileOnly(PerUidFirewall.mobileOnlyKeys(context), key, MultiUserApps.isEnabled(context))
    private fun scopeEffective(context: Context, key: String): Boolean {
        if (!mobileOnly(context, key)) return true
        val cm = context.getSystemService(ConnectivityManager::class.java) ?: return false
        val network = cm.activeNetwork ?: return false
        if (cm.getNetworkCapabilities(network) == null) return false
        return cm.isActiveNetworkMetered
    }
}
