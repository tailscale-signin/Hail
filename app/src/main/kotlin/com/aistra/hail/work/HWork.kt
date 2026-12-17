package com.aistra.hail.work

import android.os.SystemClock
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.workDataOf
import com.aistra.hail.HailApp.Companion.app
import com.aistra.hail.app.HailApi
import com.aistra.hail.app.HailData
import com.aistra.hail.utils.DecisionLog
import java.util.concurrent.TimeUnit

object HWork {
    internal const val SCREEN_OFF_WALL = "screen_off_wall"
    internal const val SCREEN_OFF_ELAPSED = "screen_off_elapsed"
    private const val SCREEN_OFF_WORK = HailApi.ACTION_FREEZE_ALL + ".screen_off"

    fun cancelScreenOffAutoFreeze() = cancelWork(SCREEN_OFF_WORK).also {
        // WorkManager returns before cancellation completes; only report the request.
        DecisionLog.begin("screen_on", "cancel_work")?.event("work_cancel_requested", null,
            "workName" to SCREEN_OFF_WORK, "status" to "REQUESTED", "reason" to "Screen-on broadcast received")
    }

    fun cancelWork(name: String) =
        WorkManager.getInstance(app).cancelUniqueWork(name)

    fun setDeferredFrozen(packageName: String, frozen: Boolean = true, minutes: Long) {
        val request = OneTimeWorkRequestBuilder<FrozenWorker>().setInputData(
            workDataOf(HailData.KEY_PACKAGE to packageName, HailData.KEY_FROZEN to frozen)
        ).setInitialDelay(minutes, TimeUnit.MINUTES).build()
        WorkManager.getInstance(app).enqueueUniqueWork(packageName, ExistingWorkPolicy.REPLACE, request)
        DecisionLog.change("home_schedule", frozen, pkg = packageName)?.event("work_enqueued", packageName,
            "workId" to request.id.toString(), "delayMinutes" to minutes, "policy" to "replace")
    }

    fun setAutoFreeze(screenOff: Boolean, source: String = "screen_off"): java.util.UUID {
        val delay = if (screenOff) HailData.autoFreezeDelay else 0L
        // Capture the trigger before queueing; never resolve a delayed job relative to "now".
        val input = if (screenOff) workDataOf(
            HailData.ACTION_LOCK to true,
            SCREEN_OFF_WALL to System.currentTimeMillis(),
            SCREEN_OFF_ELAPSED to SystemClock.elapsedRealtime()
        ) else workDataOf(HailData.ACTION_LOCK to false)
        val request = OneTimeWorkRequestBuilder<AutoFreezeWorker>().setInputData(input)
            .setInitialDelay(delay, TimeUnit.MINUTES).build()
        val name = if (screenOff) SCREEN_OFF_WORK else HailApi.ACTION_FREEZE_ALL
        WorkManager.getInstance(app).enqueueUniqueWork(name, ExistingWorkPolicy.REPLACE, request)
        DecisionLog.change(source, true)?.event("work_enqueued", null, "workId" to request.id.toString(),
            "delayMinutes" to delay, "screenOffTrigger" to screenOff, "policy" to "replace")
        return request.id
    }
}
