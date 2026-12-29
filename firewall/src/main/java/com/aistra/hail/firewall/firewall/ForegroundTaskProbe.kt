package com.aistra.hail.firewall.firewall

import android.content.Context
import android.util.Log
import android.os.SystemClock
import kotlinx.coroutines.CancellationException
import com.aistra.hail.firewall.WorkingMode
import com.aistra.hail.firewall.daemon.PersistentDaemonManager
import com.aistra.hail.firewall.shell.RootUidFirewallSession
import com.aistra.hail.firewall.shizuku.ShizukuUserServiceManager
import com.aistra.hail.firewall.ui.MainActivity
import com.aistra.hail.firewall.utils.AppKey
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.withContext
import rikka.shizuku.Shizuku

object ForegroundTaskProbe {

    private const val TAG = "ForegroundTaskProbe"
    private const val COMMAND = "fg-task"
    private const val FAILURE_BACKOFF_MS = 1_000L
    private val shizukuProbe = BoundedDiagnosticProbe<String?>(CoroutineScope(SupervisorJob() + Dispatchers.IO), 1_500L)

    sealed interface Observation {
        data class Focused(val key: String) : Observation
        data object NoFocusedTask : Observation
        data object Unavailable : Observation
    }

    @Volatile
    var isAvailable = false
        private set

    @Volatile
    private var retryAt = 0L

    suspend fun query(context: Context): String? = (observe(context) as? Observation.Focused)?.key

    private suspend fun shizukuTask(context: Context): String? = when (val sample = shizukuProbe.sample {
        if (!Shizuku.pingBinder()) null else {
            val helper = ShizukuUserServiceManager.obtain(context)
            val binding = helper?.let { ShizukuUserServiceManager.bindingEpoch(it) }
            val reply = helper?.foregroundTask
            reply.takeIf { helper != null && FirewallObservationFence.sameEpoch(binding,
                ShizukuUserServiceManager.bindingEpoch(helper)) }
        }
    }) {
        is DiagnosticSample.Value -> sample.value
        DiagnosticSample.Busy, DiagnosticSample.TimedOut -> null
    }

    /** Power management can use an authorized Shizuku session independently of firewall mode. */
    suspend fun observeShizuku(context: Context): Observation = withContext(Dispatchers.IO) {
        try { classify(shizukuTask(context.applicationContext)) }
        catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) { Observation.Unavailable }
    }

    internal suspend fun observe(context: Context): Observation = withContext(Dispatchers.IO) {
        if (!isAvailable && SystemClock.elapsedRealtime() < retryAt) return@withContext Observation.Unavailable
        val prefs = context.getSharedPreferences(MainActivity.PREF_NAME, Context.MODE_PRIVATE)
        val backend = WorkingMode.fromName(prefs.getString(MainActivity.KEY_WORKING_MODE, null))
        val raw = try {
            when (backend) {
                WorkingMode.SHIZUKU -> shizukuTask(context)
                WorkingMode.LADB -> PersistentDaemonManager(context).executeCommand(COMMAND)
                WorkingMode.ROOT -> RootUidFirewallSession.execute(
                    PerUidFirewall.extractHelperDex(context).absolutePath,
                    COMMAND
                )
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (t: Exception) {
            Log.d(TAG, "Foreground task query failed", t)
            null
        }
        val observation = if (WorkingMode.of(context) == backend) classify(raw) else Observation.Unavailable
        // A valid empty observation is not a transport failure or permission refusal.
        isAvailable = observation != Observation.Unavailable
        retryAt = if (isAvailable) 0L else SystemClock.elapsedRealtime() + FAILURE_BACKOFF_MS
        if (!isAvailable) Log.d(TAG, "Foreground task helper returned unavailable or invalid evidence")
        observation
    }

    /** Also used for the same reply obtained without the shared helper. */
    fun classify(raw: String?): Observation {
        val value = raw?.trim().orEmpty()
        val task = parse(value)
        return when {
            task != null -> Observation.Focused(task)
            value.startsWith("Error (code 2):") -> Observation.NoFocusedTask
            else -> Observation.Unavailable
        }
    }

    internal fun parse(value: String): String? {
        if (value.startsWith("Error", ignoreCase = true)) return null
        val separator = value.indexOf(':')
        if (separator <= 0) return null
        val userId = value.substring(0, separator).toIntOrNull() ?: return null
        if (userId < 0) return null
        val packageName = value.substring(separator + 1).trim()
        if (packageName != "android" && !packageName.matches(Regex("[A-Za-z_][A-Za-z0-9_]*(\\.[A-Za-z_][A-Za-z0-9_]*)+"))) return null
        return AppKey.of(userId, packageName)
    }
}
