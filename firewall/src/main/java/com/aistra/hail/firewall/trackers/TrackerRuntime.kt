package com.aistra.hail.firewall.trackers

import android.content.Context
import android.content.Intent
import android.os.Process
import android.os.SystemClock
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.workDataOf
import java.util.concurrent.TimeUnit

/** Event-driven, deferrable local work; no network constraint, VPN, foreground service or idle poller. */
object TrackerRuntime {
    internal const val TAG = "hail-offline-trackers"
    internal const val PACKAGE = "package"
    internal const val USER = "user"
    private var lastForeground = Long.MIN_VALUE

    // WorkManager can accept a request synchronously and reject it later. Let the next
    // foreground event retry an unsuccessful inventory without clearing a newer request.
    private fun schedule(inventoryAt: Long? = null, enqueue: () -> androidx.work.Operation) {
        fun failed() {
            synchronized(this) {
                if (inventoryAt != null && lastForeground == inventoryAt) lastForeground = Long.MIN_VALUE
            }
            android.util.Log.w(TAG, "Local tracker scheduling failed")
        }
        try {
            val completion = enqueue().result
            completion.addListener({
                try { completion.get() }
                catch (_: InterruptedException) { Thread.currentThread().interrupt(); failed() }
                catch (_: Exception) { failed() }
            }, java.util.concurrent.Executor { it.run() })
        } catch (_: RuntimeException) { failed() }
    }

    @Synchronized fun onForeground(context: Context, force: Boolean = false) {
        if (!TrackerPreferences.automaticScanning(context)) return
        val now = SystemClock.elapsedRealtime()
        if (!force && lastForeground != Long.MIN_VALUE && now - lastForeground < 60_000) return
        lastForeground = now
        schedule(now) {
            WorkManager.getInstance(context.applicationContext).enqueueUniqueWork(
                "$TAG-inventory", ExistingWorkPolicy.KEEP,
                OneTimeWorkRequestBuilder<TrackerScanWorker>().addTag(TAG).build())
        }
    }

    fun onPackageChanged(context: Context, intent: Intent) {
        val packageName = intent.data?.schemeSpecificPart ?: return
        // Freeze/thaw and component switches emit CHANGED without altering APK contents. Detail
        // scans refresh PackageManager state on cache hits; these events do not need a DEX rescan
        // or one WorkManager job per app in a bulk freeze operation.
        if (intent.action == Intent.ACTION_PACKAGE_CHANGED) return
        val uid = intent.getIntExtra(Intent.EXTRA_UID, -1)
        val userId = (if (uid >= 0) uid else Process.myUid()) / 100_000
        if (intent.action == Intent.ACTION_PACKAGE_REMOVED) {
            if (!intent.getBooleanExtra(Intent.EXTRA_REPLACING, false)) {
                TrackerRepository.forget(context, packageName, userId)
                TrackerScanWorker.forgetObservation(context, packageName, userId)
            }
            return
        }
        TrackerRepository.invalidate(context, packageName, userId)
        if (!TrackerPreferences.automaticScanning(context)) return
        schedule {
            WorkManager.getInstance(context.applicationContext).enqueueUniqueWork(
                "$TAG-$userId-$packageName", ExistingWorkPolicy.REPLACE,
                OneTimeWorkRequestBuilder<TrackerScanWorker>().addTag(TAG)
                    .setInputData(workDataOf(PACKAGE to packageName, USER to userId))
                    .setInitialDelay(2, TimeUnit.SECONDS).build())
        }
    }

    /** A running inventory may have passed apps whose labels were invalidated by this import. */
    fun onCatalogChanged(context: Context) {
        if (!TrackerPreferences.automaticScanning(context)) return
        schedule {
            WorkManager.getInstance(context.applicationContext).enqueueUniqueWork(
                "$TAG-inventory", ExistingWorkPolicy.REPLACE,
                OneTimeWorkRequestBuilder<TrackerScanWorker>().addTag(TAG).build())
        }
    }

    fun cancel(context: Context) {
        schedule { WorkManager.getInstance(context.applicationContext).cancelAllWorkByTag(TAG) }
    }
}
