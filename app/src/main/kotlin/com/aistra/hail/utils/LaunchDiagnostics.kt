package com.aistra.hail.utils

import android.os.Build
import com.aistra.hail.firewall.firewall.ForegroundTaskWatcher
import com.aistra.hail.firewall.firewall.LaunchObservationEvidence
import com.aistra.hail.firewall.utils.AppKey
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/** Dispatch completion is independent from bounded, optional foreground evidence. Never delays a launch. */
object LaunchDiagnostics {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    fun beforeDispatch(): LaunchObservationEvidence.Fence? = if (Build.VERSION.SDK_INT >= 30)
        ForegroundTaskWatcher.launchObservationFence() else null

    fun dispatched(packageName: String, trace: DecisionTrace?, fence: LaunchObservationEvidence.Fence?,
        recoveryPending: Boolean = false, prerequisiteFailures: Int = 0) {
        if (trace == null) return
        trace.event("launch_dispatched", packageName, "recoveryPending" to recoveryPending,
            "foregroundConfirmed" to false, "prerequisiteFailures" to prerequisiteFailures)
        scope.launch {
            val result = if (fence == null) "OBSERVER_UNAVAILABLE" else runCatching {
                ForegroundTaskWatcher.awaitLaunchObservation(AppKey.of(HPackages.myUserId, packageName), fence).name
            }.getOrDefault("OBSERVER_UNAVAILABLE")
            trace.event("launch_observation_complete", packageName, "result" to result,
                "foregroundConfirmed" to (result == "FOREGROUND_OBSERVED"))
            val dispatchOutcome = if (recoveryPending) "RECOVERY_DISPATCHED" else "DISPATCHED"
            trace.complete(if (prerequisiteFailures > 0) "PARTIAL" else dispatchOutcome,
                "launchOutcome" to dispatchOutcome, "prerequisiteFailures" to prerequisiteFailures,
                "launchObservation" to result, "foregroundConfirmed" to (result == "FOREGROUND_OBSERVED"),
                "uiReadyMeasured" to false)
        }
    }
}
