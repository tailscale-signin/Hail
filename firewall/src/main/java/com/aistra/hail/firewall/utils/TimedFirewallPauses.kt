package com.aistra.hail.firewall.utils

import android.content.Context
import android.content.SharedPreferences
import android.os.SystemClock
import android.provider.Settings
import androidx.work.BackoffPolicy
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.aistra.hail.firewall.WorkingMode
import com.aistra.hail.firewall.firewall.FirewallTargets
import com.aistra.hail.firewall.firewall.PerUidFirewall
import com.aistra.hail.firewall.ui.FirewallOperations
import com.aistra.hail.firewall.ui.MainActivity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.TimeUnit

/** Durable pauses of one explicit manual claim. Stronger owners and shared UID claims remain active.
 * WorkManager and runtime recovery restore expired intent; Android does not promise an exact wake-up.
 */
object TimedFirewallPauses {
    internal const val KEY_LEASES = "manual_firewall_timed_pauses_v1"
    private const val MAX_LEASES = 64
    const val MIN_DURATION_MS = 60_000L
    const val MAX_DURATION_MS = 24 * 60 * 60_000L
    private val storageLock = Any()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val timers = mutableMapOf<String, Job>()

    /** Shared short read/modify/write section for selection preferences. Never perform IPC here. */
    fun <T> withSelectionEdit(edit: () -> T): T = synchronized(storageLock, edit)

    data class Lease(val key: String, val uid: Int, val expiresElapsedRealtimeMs: Long,
        val remainingMs: Long, val restorePending: Boolean, val identityChanged: Boolean,
        val owner: ProtectionOwner = ProtectionOwner.MANUAL, val policyChanged: Boolean = false)

    fun leases(context: Context): Map<String, Lease> {
        val now = SystemClock.elapsedRealtime()
        val boot = boot(context)
        return runCatching { records(prefs(context)).mapValues { (_, value) ->
            Lease(value.key, value.uid, value.expiresElapsed, value.remaining(boot, now),
                value.phase == TimedFirewallPausePolicy.Phase.RESTORING || value.expired(boot, now),
                value.phase == TimedFirewallPausePolicy.Phase.IDENTITY_CHANGED,
                policyChanged = value.phase == TimedFirewallPausePolicy.Phase.POLICY_CHANGED)
        } }.getOrDefault(emptyMap())
    }

    fun pause(context: Context, key: String, durationMs: Long): Deferred<FirewallOperationReceipt> =
        FirewallOperations.timedPause(context, AppKey.normalize(key), durationMs)

    fun resume(context: Context, key: String): Deferred<FirewallOperationReceipt> =
        FirewallOperations.resumeTimedPauses(context, AppKey.normalize(key))

    /** Startup, foreground, package and backend events retry saved debt without creating new pauses. */
    fun requestRecovery(context: Context) {
        if (runCatching { records(prefs(context)).isEmpty() }.getOrDefault(true)) return
        val app = context.applicationContext
        scope.launch { resumeSavedPauses(app) }
    }

    private suspend fun resumeSavedPauses(app: Context) {
        try { FirewallOperations.resumeTimedPauses(app).await() }
        catch (cancelled: kotlinx.coroutines.CancellationException) { throw cancelled }
        catch (_: Exception) { android.util.Log.w("HailTimedPause", "Pause recovery deferred to scheduled work") }
    }

    /** Call before accepting a newer explicit app setting. This only cancels old restoration intent. */
    fun cancelForExplicitEdit(context: Context, keys: Collection<String>, restoreSelection: Boolean = false) {
        val preferences = prefs(context)
        synchronized(storageLock) {
            val selectedKeys = keys.map(AppKey::normalize).toSet()
            val before = records(preferences)
            val removed = before.keys.intersect(selectedKeys)
            if (removed.isEmpty()) return
            val selected = if (restoreSelection) preferences.getStringSet(MainActivity.KEY_SELECTED_APPS, emptySet()).orEmpty() + removed else null
            save(preferences, before - removed, selected)
        }
    }

    internal fun cancelAllForProfile(prefs: SharedPreferences) = save(prefs, emptyMap())

    internal fun records(prefs: SharedPreferences): Map<String, TimedFirewallPausePolicy.Record> = synchronized(storageLock) {
        val raw = prefs.getString(KEY_LEASES, null) ?: return@synchronized emptyMap()
        check(raw.length <= 131_072) { "Pause ledger is too large [POLICY_STORE_FAILED]" }
        val json = JSONArray(raw)
        check(json.length() <= MAX_LEASES) { "Pause ledger exceeds its limit [POLICY_STORE_FAILED]" }
        buildMap {
            for (i in 0 until json.length()) {
                val item = json.getJSONObject(i)
                val key = AppKey.normalize(item.getString("key"))
                check(key.length in 1..512 && !AppKey.isSecondary(key)) { "Unsupported pause identity [POLICY_STORE_FAILED]" }
                val record = TimedFirewallPausePolicy.Record(key, item.getInt("uid"), item.getString("installation"),
                    item.getString("policy"), item.getLong("createdElapsed"), item.getLong("expiresElapsed"),
                    item.getInt("boot"), TimedFirewallPausePolicy.Phase.valueOf(item.getString("phase")))
                check(record.uid >= 0 && record.boot >= 0 && record.createdElapsed >= 0 &&
                    record.expiresElapsed > record.createdElapsed && record.expiresElapsed - record.createdElapsed <= MAX_DURATION_MS &&
                    record.installation.length == 64 && record.policy.length == 64) { "Invalid pause record [POLICY_STORE_FAILED]" }
                put(key, record)
            }
        }
    }

    /** Selection and lease phase are persisted together before any network mutation. */
    internal fun save(prefs: SharedPreferences, records: Map<String, TimedFirewallPausePolicy.Record>,
        selection: Set<String>? = null) = synchronized(storageLock) {
        require(records.size <= MAX_LEASES)
        val before = prefs.getString(KEY_LEASES, null)
        val oldSelected = prefs.getStringSet(MainActivity.KEY_SELECTED_APPS, emptySet()).orEmpty().toSet()
        val oldCount = prefs.getInt(MainActivity.KEY_SELECTED_COUNT, oldSelected.size)
        val json = JSONArray(records.values.sortedBy { it.key }.map { record -> JSONObject().apply {
            put("key", record.key); put("uid", record.uid); put("installation", record.installation)
            put("policy", record.policy); put("createdElapsed", record.createdElapsed)
            put("expiresElapsed", record.expiresElapsed); put("boot", record.boot); put("phase", record.phase.name)
        } })
        val accepted = prefs.edit().putString(KEY_LEASES, json.toString()).apply {
            if (selection != null) putStringSet(MainActivity.KEY_SELECTED_APPS, selection.toSet())
                .putInt(MainActivity.KEY_SELECTED_COUNT, selection.size)
        }.commit()
        if (!accepted) {
            prefs.edit().apply {
                if (before == null) remove(KEY_LEASES) else putString(KEY_LEASES, before)
                if (selection != null) putStringSet(MainActivity.KEY_SELECTED_APPS, oldSelected).putInt(MainActivity.KEY_SELECTED_COUNT, oldCount)
            }.commit()
            error("Could not persist timed pause [POLICY_STORE_FAILED]")
        }
        synchronized(timers) {
            (timers.keys - records.keys).forEach { timers.remove(it)?.cancel() }
        }
    }

    internal fun update(prefs: SharedPreferences, record: TimedFirewallPausePolicy.Record): Boolean = synchronized(storageLock) {
        val current = records(prefs)
        if (!TimedFirewallPausePolicy.sameRequest(current[record.key], record)) return@synchronized false
        save(prefs, current + (record.key to record))
        true
    }

    internal fun remove(prefs: SharedPreferences, key: String) = synchronized(storageLock) { save(prefs, records(prefs) - key) }

    internal fun current(context: Context, prefs: SharedPreferences, record: TimedFirewallPausePolicy.Record): Boolean =
        TimedFirewallPausePolicy.sameRequest(records(prefs)[record.key], record) &&
            policy(context, prefs, record.key) == record.policy && !FirewallControlRequests.hasPendingProfile(prefs)

    /** Read the latest selection immediately at the commit, never retain one across backend IPC. */
    internal fun completeRestoration(context: Context, prefs: SharedPreferences,
        record: TimedFirewallPausePolicy.Record): Boolean = synchronized(storageLock) {
        if (!current(context, prefs, record)) return@synchronized false
        save(prefs, records(prefs) - record.key,
            prefs.getStringSet(MainActivity.KEY_SELECTED_APPS, emptySet()).orEmpty() + record.key)
        true
    }

    internal fun policy(context: Context, prefs: SharedPreferences, key: String): String {
        val modes = FirewallTargets.parseAppModes(prefs.getString(MainActivity.KEY_APP_MODES, "{}"))
        val scopes = prefs.getStringSet(MainActivity.KEY_MOBILE_ONLY_APPS, emptySet()).orEmpty()
        return ProtectionPolicyRevision.hash(listOf(AppKey.normalize(key), FirewallUtils.firewallMode(prefs).name,
            modes[key] ?: FirewallTargets.APP_MODE_INHERIT, WorkingMode.of(context).name,
            MultiUserApps.isEnabled(context), FirewallTargets.isMobileOnly(scopes, key, MultiUserApps.isEnabled(context)))
            .joinToString("|"))
    }

    /** PackageManager installation timestamps supplement the fresh exact-user UID check.
     * Secondary-user pauses are unavailable until that backend can supply equally strong stamps.
     */
    internal suspend fun installation(context: Context, key: String): Pair<Int, String>? {
        if (AppKey.isSecondary(key)) return null
        val uid = PerUidFirewall.resolveUidChecked(context, key) ?: return null
        val info = runCatching { context.packageManager.getPackageInfo(AppKey.packageOf(key), 0) }.getOrNull() ?: return null
        if (info.firstInstallTime <= 0 || info.applicationInfo?.uid != uid ||
            uid / AppIds.PER_USER_RANGE != context.applicationInfo.uid / AppIds.PER_USER_RANGE) return null
        return uid to ProtectionPolicyRevision.hash("$key|$uid|${info.firstInstallTime}|${info.lastUpdateTime}")
    }

    internal fun boot(context: Context): Int = Settings.Global.getInt(context.contentResolver, Settings.Global.BOOT_COUNT, -1)

    /** Admission requires durable work registration before removing a selection. */
    internal fun ensureScheduled(context: Context, key: String, delayMs: Long) {
        val request = OneTimeWorkRequestBuilder<TimedFirewallPauseWorker>()
            .setInitialDelay(delayMs.coerceAtLeast(0), TimeUnit.MILLISECONDS)
            .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 30, TimeUnit.SECONDS).build()
        WorkManager.getInstance(context.applicationContext).enqueueUniqueWork(
            "hail-manual-pause-${ProtectionPolicyRevision.hash(key)}", ExistingWorkPolicy.REPLACE, request)
            .result.get(5, TimeUnit.SECONDS)
    }

    internal fun scheduleInProcess(context: Context, record: TimedFirewallPausePolicy.Record) {
        val app = context.applicationContext
        val delayMs = if (record.phase == TimedFirewallPausePolicy.Phase.PAUSED)
            record.remaining(boot(app), SystemClock.elapsedRealtime()) else 30_000L
        synchronized(timers) {
            if (timers[record.key]?.isActive == true) return
            timers[record.key] = scope.launch {
                delay(delayMs)
                synchronized(timers) { timers.remove(record.key) }
                resumeSavedPauses(app)
            }
        }
    }

    internal fun hasRecoveryDebt(context: Context): Boolean {
        val now = SystemClock.elapsedRealtime()
        val boot = boot(context)
        return runCatching { records(prefs(context)).values.any {
            it.phase !in setOf(TimedFirewallPausePolicy.Phase.IDENTITY_CHANGED, TimedFirewallPausePolicy.Phase.POLICY_CHANGED) &&
                (it.phase != TimedFirewallPausePolicy.Phase.PAUSED || it.expired(boot, now))
        } }.getOrDefault(true)
    }

    private fun prefs(context: Context) = context.getSharedPreferences(MainActivity.PREF_NAME, Context.MODE_PRIVATE)
}

class TimedFirewallPauseWorker(context: Context, parameters: WorkerParameters) : CoroutineWorker(context, parameters) {
    override suspend fun doWork(): Result = try {
        FirewallOperations.resumeTimedPauses(applicationContext).await()
        if (TimedFirewallPauses.hasRecoveryDebt(applicationContext)) Result.retry() else Result.success()
    } catch (cancelled: kotlinx.coroutines.CancellationException) { throw cancelled
    } catch (_: Exception) { Result.retry() }
}
