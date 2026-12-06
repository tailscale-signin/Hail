package com.aistra.hail.privacy

import android.content.Context
import android.os.PowerManager
import android.os.SystemClock
import com.aistra.hail.app.AppManager
import com.aistra.hail.firewall.firewall.ForegroundTaskProbe
import com.aistra.hail.firewall.firewall.ForegroundTaskWatcher
import com.aistra.hail.firewall.privacy.ForegroundPrivacyEvents
import com.aistra.hail.firewall.utils.AppKey
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** Existing task callbacks plus one delayed verification per departure; no usage-history polling. */
internal class BackgroundIsolationController(private val context: Context, private val scope: CoroutineScope) {
    private val policy = RefreezePolicy()
    private val jobs = linkedMapOf<String, Job>()
    @Volatile private var observed: String? = null
    private val screenOff = ScreenOffForegroundEvidence()

    suspend fun observe(key: String?) {
        observed = key
        if (key == null || AppKey.packageOf(key) !in OVERLAYS)
            screenOff.observe(key, interactive(), SystemClock.elapsedRealtime(), ForegroundTaskWatcher.restartCount)
        val settings = PrivacyRuntime.settings(context)
        if (!settings.refreezeOnLeave || key == null) { cancelAll(); return }
        jobs.remove(key)?.cancel()
        val managed = PrivacyAutomationSafety.selected().mapTo(linkedSetOf()) { PrivacyAutomationSafety.key(context, it) }
        val ticket = policy.observe(key, managed) ?: return
        jobs.remove(ticket.packageName)?.cancel()
        if (jobs.size >= 512) jobs.remove(jobs.keys.first())?.cancel()
        jobs[ticket.packageName] = scope.launch {
            try {
                delay(settings.delaySeconds * 1_000L)
                if (!PrivacyRuntime.settings(context).refreezeOnLeave || !interactive()) return@launch
                val current = ForegroundTaskProbe.query(context)
                if (!policy.current(ticket, current)) return@launch
                val pkg = AppKey.packageOf(ticket.packageName)
                if (pkg !in PrivacyAutomationSafety.eligible(context, setOf(pkg), setOf(AppKey.packageOf(current!!)))) return@launch
                AppManager.changeFrozen(setOf(pkg), true, includeLabel = false, source = "privacy_refreeze", trace = null,
                    installedOnly = true, admissionCheck = {
                        PrivacyRuntime.settings(context).refreezeOnLeave && interactive() &&
                            ForegroundPrivacyEvents.observerActive && policy.current(ticket, observed) &&
                            !PrivacyAutomationSafety.busy(context)
                    })
            } finally {
                if (jobs[ticket.packageName] === currentCoroutineContext()[Job]) jobs.remove(ticket.packageName)
            }
        }
    }
    fun cancelPackage(packageName: String) {
        val key = PrivacyAutomationSafety.key(context, packageName)
        policy.cancel(key)
        jobs.remove(key)?.cancel()
    }
    fun cancelAll() {
        policy.reset()
        jobs.values.forEach { it.cancel() }
        jobs.clear()
    }
    fun resetObservation() { cancelAll(); screenOff.reset() }
    fun screenOffForeground(): Set<String>? = screenOff.atScreenOff(interactive(), ForegroundPrivacyEvents.observerActive,
        SystemClock.elapsedRealtime(), ForegroundTaskWatcher.restartCount)?.let { setOf(AppKey.packageOf(it)) }
    private fun interactive() = context.getSystemService(PowerManager::class.java)?.isInteractive == true
    private companion object {
        val OVERLAYS = setOf("com.android.systemui", "com.android.keyguard", "com.android.permissioncontroller",
            "com.google.android.permissioncontroller", "com.android.packageinstaller", "com.google.android.packageinstaller")
    }
}
