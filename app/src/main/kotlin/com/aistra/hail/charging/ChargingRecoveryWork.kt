package com.aistra.hail.charging

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import kotlinx.coroutines.CancellationException
import java.util.concurrent.TimeUnit

/**
 * A safety net for the visible monitor. If Android stops it while bypass is on, nothing else
 * would enforce the lower limit until Hail is opened. Android may defer this work.
 */
internal object ChargingRecoveryWork {
    private const val NAME = "hail_charging_recovery"

    fun sync(context: Context) {
        val app = context.applicationContext
        runCatching {
            val store = ChargingStore(app)
            val work = WorkManager.getInstance(app)
            if (store.config().enabled || store.pending()) work.enqueueUniquePeriodicWork(NAME,
                ExistingPeriodicWorkPolicy.KEEP,
                PeriodicWorkRequestBuilder<ChargingRecoveryWorker>(15, TimeUnit.MINUTES).build())
            else work.cancelUniqueWork(NAME)
        }.onFailure { com.aistra.hail.utils.HLog.e(it) }
    }
}

class ChargingRecoveryWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val store = ChargingStore(applicationContext)
        // Respect "Resume monitor after reboot" being off, but never leave an active request unattended.
        if (!store.pending() && !(store.config().enabled && store.config().boot)) return Result.success()
        return try {
            // Android can refuse a foreground service from the background. One check still enforces the limits.
            if (!ChargingMonitorService.start(applicationContext)) ChargingRuntime.tick(applicationContext)
            Result.success()
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) { Result.retry() }
    }
}
