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
import kotlinx.coroutines.withContext
import rikka.shizuku.Shizuku

object ForegroundTaskProbe {

    private const val TAG = "ForegroundTaskProbe"
    private const val COMMAND = "fg-task"
    private const val FAILURE_BACKOFF_MS = 1_000L

    @Volatile
    var isAvailable = false
        private set

    @Volatile
    private var retryAt = 0L

    suspend fun query(context: Context): String? = withContext(Dispatchers.IO) {
        if (!isAvailable && SystemClock.elapsedRealtime() < retryAt) return@withContext null
        val prefs = context.getSharedPreferences(MainActivity.PREF_NAME, Context.MODE_PRIVATE)
        val raw = try {
            when (WorkingMode.fromName(prefs.getString(MainActivity.KEY_WORKING_MODE, null))) {
                WorkingMode.SHIZUKU ->
                    if (!Shizuku.pingBinder()) null
                    else ShizukuUserServiceManager.obtain(context)?.foregroundTask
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
        val value = raw?.trim().orEmpty()
        val task = parse(value)
        // A valid empty observation is not a dead helper. Malformed payloads
        // and transport errors must not advertise a healthy foreground probe.
        if (task != null || value.startsWith("Error (code 2):")) {
            isAvailable = true
            retryAt = 0L
            return@withContext task
        }
        isAvailable = false
        retryAt = SystemClock.elapsedRealtime() + FAILURE_BACKOFF_MS
        Log.d(TAG, "Foreground task helper returned unavailable or invalid evidence")
        null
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
