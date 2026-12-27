package com.aistra.hail.rog.power

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import java.util.concurrent.TimeUnit

/** WorkManager persists recovery across process death and reboot. Android may defer execution. */
internal object BatteryRecoveryWork {
    private const val PERIODIC = "hail_battery_policy_recovery"
    private const val EXPIRY = "hail_battery_exemption_expiry"
    private var scheduled: Boolean? = null
    private var scheduledDeadline: Long? = null

    /** Recover a selector test if the process dies while the user checks ASUS settings. */
    fun scheduleSelectorTestRecovery(context: Context) {
        val request = OneTimeWorkRequestBuilder<BatteryRecoveryWorker>()
            .setInitialDelay(90, TimeUnit.SECONDS).build()
        WorkManager.getInstance(context.applicationContext).enqueueUniqueWork(
            "hail_asus_selector_test_recovery", ExistingWorkPolicy.REPLACE, request)
    }

    /** Persist notification actions before the broadcast finishes. */
    fun enqueueAction(context: Context, pkg: String, uid: Int, installed: Long, pause: Boolean, requestedAt: Long) {
        val request = OneTimeWorkRequestBuilder<BatteryActionWorker>()
            .setInputData(workDataOf("package" to pkg, "uid" to uid, "installed" to installed,
                "pause" to pause, "at" to requestedAt)).build()
        WorkManager.getInstance(context).enqueueUniqueWork("$EXPIRY:action:$pkg",
            ExistingWorkPolicy.APPEND_OR_REPLACE, request).result.get(8, TimeUnit.SECONDS)
    }

    @Synchronized fun sync(context: Context, needed: Boolean, deadline: Long?, now: Long) {
        val work = WorkManager.getInstance(context.applicationContext)
        if (scheduled != needed) {
            if (needed) {
                val request = PeriodicWorkRequestBuilder<BatteryRecoveryWorker>(15, TimeUnit.MINUTES).build()
                work.enqueueUniquePeriodicWork(PERIODIC, ExistingPeriodicWorkPolicy.KEEP, request)
            } else work.cancelUniqueWork(PERIODIC)
            scheduled = needed
        }
        val next = deadline?.takeIf { needed && it > now }
        if (scheduledDeadline != next) {
            // Never cancel an expiry worker that has already started. It may be
            // performing restoration after the process was restarted.
            scheduledDeadline?.takeIf { it > now }?.let { work.cancelUniqueWork("$EXPIRY:$it") }
            if (next != null) {
                val request = OneTimeWorkRequestBuilder<BatteryRecoveryWorker>()
                    .setInitialDelay((next - now).coerceAtLeast(0), TimeUnit.MILLISECONDS).build()
                work.enqueueUniqueWork("$EXPIRY:$next", ExistingWorkPolicy.KEEP, request)
            }
            scheduledDeadline = next
        }
    }
}

class BatteryRecoveryWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result = try {
        BatterySaverRuntime.recover(applicationContext)
        Result.success()
    } catch (cancelled: kotlinx.coroutines.CancellationException) {
        throw cancelled
    } catch (_: Exception) {
        Result.retry()
    }
}

class BatteryActionWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val pkg = inputData.getString("package") ?: return Result.failure()
        // Discard pre-upgrade work without an installation identity. Returning
        // success lets any newer actions in the same WorkManager chain run.
        val uid = inputData.getInt("uid", -1)
        val installed = inputData.getLong("installed", -1)
        if (uid < 0 || installed < 0) return Result.success()
        val target = ManagedApp(pkg, uid, installed, owned = false)
        val at = inputData.getLong("at", 0)
        if (!com.aistra.hail.rog.RogPowerControls.packageName(pkg) || at <= 0) return Result.failure()
        return try {
            BatterySaverRuntime.initialize(applicationContext)
            BatterySaverRuntime.exempt(applicationContext, target, inputData.getBoolean("pause", false), at)
            Result.success()
        } catch (cancelled: kotlinx.coroutines.CancellationException) {
            throw cancelled
        } catch (_: Exception) { Result.retry() }
    }
}
