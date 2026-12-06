package com.aistra.hail.firewall.trackers

import android.content.Context
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.os.Process
import android.os.SystemClock
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import com.aistra.hail.firewall.utils.AppKey
import com.aistra.hail.firewall.utils.MultiUserApps
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlin.coroutines.coroutineContext

/** One shared queue scans changed APKs and validates existing cache entries without blocking UI. */
class TrackerScanWorker(context: Context, parameters: WorkerParameters) : CoroutineWorker(context, parameters) {
    private data class Target(val packageName: String, val userId: Int, val updatedAt: Long, val isSystem: Boolean)

    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        val context = applicationContext
        if (!TrackerPreferences.automaticScanning(context)) return@withContext Result.success()
        val requestedPackage = inputData.getString(TrackerRuntime.PACKAGE)
        val requestedUser = inputData.getInt(TrackerRuntime.USER, Process.myUid() / 100_000)
        val started = SystemClock.elapsedRealtime()
        val observations = context.getSharedPreferences(OBSERVATIONS, Context.MODE_PRIVATE)
        try {
            var retryChangedInstallation = false
            val targets = installedTargets(context).filter {
                requestedPackage == null || (it.packageName == requestedPackage && it.userId == requestedUser)
            }
            for (target in targets) {
                coroutineContext.ensureActive()
                if (!TrackerPreferences.automaticScanning(context)) break
                // Leave enough time for WorkManager to checkpoint and reschedule a large inventory.
                if (SystemClock.elapsedRealtime() - started > 7 * 60_000 && runAttemptCount < 3)
                    return@withContext Result.retry()
                val key = AppKey.of(target.userId, target.packageName)
                val result = TrackerRepository.scan(context, target.packageName, target.userId, priority = false)
                if (result is TrackerScanner.ScanResult.Success && result.complete) {
                    var ruleTarget: Pair<Boolean, Boolean>? = null
                    // Inventory and package-event workers may finish out of order. Serialize the
                    // final identity check and checkpoint for this package, not the long scan.
                    checkpointLocks[(key.hashCode() and Int.MAX_VALUE) % checkpointLocks.size].withLock {
                        val fresh = currentTarget(context, target.packageName, target.userId) ?: return@withLock
                        val currentStamp = TrackerScanner.installationStamp(context, target.packageName, target.userId)
                        val decision = TrackerObservationPolicy.decide(result.installationStamp, currentStamp,
                            observations.getString(key, null), fresh.updatedAt, TrackerPreferences.enabledSince(context))
                        if (decision == null) {
                            retryChangedInstallation = true
                            return@withLock
                        }
                        // Persist consumption before attempting selection: explicit Off, exclusions,
                        // or an unsupported backend must not replay this event on a later enable.
                        if (!observations.edit().putString(key, result.installationStamp).commit()) {
                            retryChangedInstallation = true
                            return@withLock
                        }
                        ruleTarget = decision.newOrUpdated to fresh.isSystem
                    }
                    ruleTarget?.let { (newOrUpdated, isSystem) ->
                        TrackerAutoRules.apply(context, target.packageName, target.userId, result, newOrUpdated, isSystem)
                    }
                }
            }
            if (retryChangedInstallation && runAttemptCount < 2) Result.retry() else Result.success()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            // A temporarily locked profile or unavailable package must not disable unrelated apps.
            if (runAttemptCount < 2) Result.retry() else Result.failure()
        }
    }

    @Suppress("DEPRECATION")
    private fun installedTargets(context: Context): List<Target> {
        val ownUser = Process.myUid() / 100_000
        val targets = context.packageManager.getInstalledPackages(PackageManager.MATCH_DISABLED_COMPONENTS).mapNotNull { info ->
            val appInfo = info.applicationInfo ?: return@mapNotNull null
            Target(info.packageName, ownUser, info.lastUpdateTime, appInfo.flags and ApplicationInfo.FLAG_SYSTEM != 0)
        }.toMutableList()
        if (MultiUserApps.isEnabled(context)) {
            // Reuse the existing profile inventory. Scanning never starts a privileged shell or
            // requests additional access just to discover another user's installed applications.
            MultiUserApps.cachedSnapshot(context).apps.filter { it.userId != ownUser }.forEach { app ->
                targets.add(Target(app.packageName, app.userId, 0, app.isSystem))
            }
        }
        return targets.distinctBy { AppKey.of(it.userId, it.packageName) }
    }

    @Suppress("DEPRECATION")
    private fun currentTarget(context: Context, packageName: String, userId: Int): Target? = try {
        if (userId == Process.myUid() / 100_000) {
            val info = context.packageManager.getPackageInfo(packageName, PackageManager.MATCH_DISABLED_COMPONENTS)
            info.applicationInfo?.takeIf { it.uid >= 0 && it.uid / 100_000 == userId }?.let {
                Target(packageName, userId, info.lastUpdateTime, it.flags and ApplicationInfo.FLAG_SYSTEM != 0)
            }
        } else {
            MultiUserApps.cachedSnapshot(context).apps.firstOrNull { it.packageName == packageName && it.userId == userId }
                ?.let { Target(packageName, userId, 0, it.isSystem) }
        }
    } catch (_: PackageManager.NameNotFoundException) { null }

    companion object {
        private const val OBSERVATIONS = "HailTrackerInstallObservations"
        private val checkpointLocks = Array(32) { Mutex() }
        fun forgetObservation(context: Context, packageName: String, userId: Int) {
            context.getSharedPreferences(OBSERVATIONS, Context.MODE_PRIVATE).edit()
                .remove(AppKey.of(userId, packageName)).apply()
        }
    }
}
