package com.aistra.hail.work

import android.content.Context
import android.os.SystemClock
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import com.aistra.hail.HailApp.Companion.app
import com.aistra.hail.app.AppManager
import com.aistra.hail.app.HailData
import com.aistra.hail.services.AutoFreezeService
import com.aistra.hail.ui.FreezeFeedback
import com.aistra.hail.utils.DecisionLog
import com.aistra.hail.utils.HSystem
import com.aistra.hail.utils.ScreenOffForegroundPolicy
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

class AutoFreezeWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        val context = applicationContext
        val screenOff = inputData.getBoolean(HailData.ACTION_LOCK, true)
        val mode = HailData.workingMode
        val triggerWall = inputData.getLong(HWork.SCREEN_OFF_WALL, -1L)
        val triggerElapsed = inputData.getLong(HWork.SCREEN_OFF_ELAPSED, -1L)
        val trace = DecisionLog.change("auto_freeze", true, mode)
        if (trace != null) {
            val nowElapsed = SystemClock.elapsedRealtime()
            val clockCurrent = screenOff && ScreenOffForegroundPolicy.isCurrentClock(
                triggerWall, triggerElapsed, System.currentTimeMillis(), nowElapsed)
            // Includes the requested initial delay. Do not infer a wait across a reboot or clock change.
            trace.event("worker_started", null, "workId" to id.toString(), "screenOffTrigger" to screenOff,
                "triggerWallMs" to triggerWall.takeIf { screenOff && it > 0L },
                "triggerClockCurrent" to clockCurrent.takeIf { screenOff },
                "elapsedSinceTriggerMs" to (nowElapsed - triggerElapsed).takeIf { clockCurrent })
        }
        suspend fun skip(reason: String): Result {
            trace?.skipped(null, reason)
            trace?.complete("SKIPPED", "reason" to reason)
            if (!screenOff) withContext(Dispatchers.Main.immediate) { FreezeFeedback.showSkipped() }
            return Result.success()
        }
        if (screenOff && !HailData.autoFreezeAfterLock) return@withContext skip("Auto-freeze after lock is off")
        if (screenOff && HSystem.isInteractive(context)) return@withContext skip("Screen is interactive")
        if (HailData.skipWhileCharging && HSystem.isCharging(context)) return@withContext skip("Skip while charging is enabled")
        fun currentScreenOff(): Boolean = !HSystem.isInteractive(context) &&
            HailData.autoFreezeAfterLock && ScreenOffForegroundPolicy.isCurrentClock(
                triggerWall, triggerElapsed, System.currentTimeMillis(), SystemClock.elapsedRealtime()
            )

        val foreground = if (screenOff) {
            // Mandatory for screen-off automation, independent of the optional manual setting.
            if (!currentScreenOff()) return@withContext skip("Screen-off session is stale or missing")
            if (!HSystem.checkOpUsageStats(context)) return@withContext skip("Foreground protection requires usage access")
            var resolved: Set<String>? = null
            // A freshly delivered broadcast may precede persistence of the screen-state event.
            for (waitMillis in listOf(0L, 200L, 500L, 1_000L)) {
                if (waitMillis > 0L) delay(waitMillis)
                if (!currentScreenOff()) return@withContext skip("Screen-off session ended")
                resolved = HSystem.foregroundAtScreenOff(context, triggerWall)
                if (resolved != null) break
            }
            resolved ?: return@withContext skip("Foreground at screen-off could not be verified")
        } else if (HailData.skipForegroundApp) {
            val pkg = HSystem.foregroundPackage(context)
                ?: return@withContext skip("Foreground package could not be determined")
            setOf(pkg)
        } else emptySet()
        val notifying = if (HailData.skipNotifyingApp) AutoFreezeService.notifyingPackages()
            ?: return@withContext skip("Notification access unavailable") else emptySet()
        // Preserve enabled input methods and avoid repeatedly submitting explicit Android refusals.
        val enabledInputMethods = runCatching {
            context.getSystemService(android.view.inputmethod.InputMethodManager::class.java)
                ?.enabledInputMethodList?.map { it.packageName }?.toSet().orEmpty()
        }.getOrDefault(emptySet())
        val packages = withContext(Dispatchers.Main.immediate) {
            HailData.checkedList.mapNotNull {
                val reason = when {
                    it.whitelisted -> "Whitelisted"
                    it.packageName in foreground -> if (screenOff) "Foreground at screen-off" else "Foreground package"
                    it.packageName in notifying -> "Active notification"
                    it.packageName in enabledInputMethods -> "Enabled input method is protected from automatic freeze"
                    else -> AppManager.automaticFreezeRestriction(it.packageName, mode)
                }
                if (reason == null) it.packageName else {
                    trace?.skipped(it.packageName, reason)
                    null
                }
            }
        }
        // Wake cancellation is separate from explicit manual work; recheck immediately
        // before passing the filtered list to the existing freeze/disable/stop implementation.
        if (screenOff && !currentScreenOff()) return@withContext skip("Screen-off session ended before freeze")
        val result = try {
            AppManager.changeFrozen(packages, true, includeLabel = false, mode = mode,
                source = if (screenOff) "auto_freeze" else "manual_auto_freeze", trace = trace,
                admissionCheck = if (screenOff) ({ currentScreenOff() }) else null, installedOnly = true)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            trace?.error("freeze_request_failed", null, e)
            if (!screenOff) withContext(Dispatchers.Main.immediate) { FreezeFeedback.showFailure() }
            return@withContext Result.failure()
        }
        app.setAutoFreezeService()
        if (!screenOff) withContext(Dispatchers.Main.immediate) { FreezeFeedback.show(result) }
        if (result.failed.isEmpty()) Result.success() else Result.failure()
    }
}
