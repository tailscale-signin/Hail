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
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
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
                val pkg = AppKey.packageOf(ticket.packageName)
                val installation = withContext(Dispatchers.IO) {
                    PrivacyAutomationSafety.identity(context, pkg)
                } ?: return@launch
                delay(settings.delaySeconds * 1_000L)
                if (!PrivacyRuntime.settings(context).refreezeOnLeave || !interactive()) return@launch
                if (!policy.current(ticket, observed)) return@launch
                AppManager.changeFrozen(setOf(pkg), true, includeLabel = false, source = "privacy_refreeze", trace = null,
                    installedOnly = true, admissionCheck = {
                        PrivacyRuntime.settings(context).refreezeOnLeave && interactive() &&
                            ForegroundPrivacyEvents.observerActive && policy.current(ticket, observed) &&
                            !PrivacyAutomationSafety.busy(context)
                    },
                    refreshAdmission = {
                        // Another operation may hold the mutation gate beyond the delay.
                        // Recheck focus, whitelist, shared UID and notification exclusions there.
                        val latest = ForegroundTaskProbe.query(context)
                        policy.current(ticket, latest) && latest != null &&
                            pkg in PrivacyAutomationSafety.eligible(context, setOf(pkg), setOf(AppKey.packageOf(latest)))
                    },
                    beforeApply = { _, _ ->
                        check(PrivacyAutomationSafety.identity(context, pkg) == installation) {
                            "App installation changed before refreeze"
                        }
                    })
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                // A vanished app or disconnected observer cannot authorize another attempt.
                if (jobs[ticket.packageName] === currentCoroutineContext()[Job]) policy.cancel(ticket.packageName)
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
        val pending = jobs.values.toList()
        jobs.clear()
        pending.forEach { it.cancel() }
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
