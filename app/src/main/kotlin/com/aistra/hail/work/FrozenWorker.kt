package com.aistra.hail.work

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import com.aistra.hail.app.AppManager
import com.aistra.hail.app.HailData
import com.aistra.hail.utils.DecisionLog
import com.aistra.hail.utils.HPackages
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

class FrozenWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        val pkg = inputData.getString(HailData.KEY_PACKAGE)
        val frozen = inputData.getBoolean(HailData.KEY_FROZEN, true)
        val trace = DecisionLog.change("home_schedule", frozen, pkg = pkg)
        trace?.event("worker_started", pkg, "workId" to id.toString())
        val target = DeferredTarget(
            inputData.getInt(HWork.TARGET_UID, -1),
            inputData.getLong(HWork.TARGET_INSTALLED_AT, -1L)
        )
        val mode = HailData.workingMode
        fun current() = pkg != null && pkg != applicationContext.packageName &&
            pkg in HailData.selection.packages && mode == HailData.workingMode &&
            target.matches(DeferredTarget.read(pkg), HPackages.myUserId)
        if (pkg == null || !current()) {
            trace?.skipped(pkg, "Scheduled app is unavailable, unmanaged or its installation changed")
            trace?.complete("SKIPPED")
            return@withContext Result.failure()
        }
        try {
            // Check again inside the mutation gate, after higher-priority launches finish.
            val result = AppManager.changeFrozen(listOf(pkg), frozen, includeLabel = false, mode = mode,
                source = "home_schedule", trace = trace, admissionCheck = ::current, installedOnly = true)
            if (!result.hasFailures && result.confirmedInstalledCount == 1) Result.success() else Result.failure()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            trace?.error("scheduled_request_failed", pkg, error)
            Result.failure()
        }
    }
}
