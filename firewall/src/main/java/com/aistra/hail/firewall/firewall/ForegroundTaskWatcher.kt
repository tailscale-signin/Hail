package com.aistra.hail.firewall.firewall

import android.content.Context
import android.util.Log
import com.aistra.hail.firewall.WorkingMode
import com.aistra.hail.firewall.daemon.PersistentDaemonManager
import com.aistra.hail.firewall.shell.RootForegroundWatchSession
import com.aistra.hail.firewall.shizuku.IShizuWallForegroundListener
import com.aistra.hail.firewall.shizuku.ShizukuUserServiceManager
import com.aistra.hail.firewall.ui.MainActivity
import java.net.Socket
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import rikka.shizuku.Shizuku
import java.util.concurrent.atomic.AtomicLong

object ForegroundTaskWatcher {

    private const val TAG = "ForegroundTaskWatcher"
    private const val WATCH_COMMAND = "fg-watch"
    private const val KEEPALIVE = "."

    @Volatile
    var isActive = false
        private set

    @Volatile
    var mode: WorkingMode? = null
        private set
    private var socket: Socket? = null
    private var reader: Thread? = null
    private var shizukuListener: IShizuWallForegroundListener? = null
    private val generation = AtomicLong()

    suspend fun start(context: Context, onTask: (String) -> Unit): Boolean = withContext(Dispatchers.IO) {
        stop()
        val expectedGeneration = generation.get()
        val currentTask: (String) -> Unit = { task -> if (generation.get() == expectedGeneration) onTask(task) }
        val prefs = context.getSharedPreferences(MainActivity.PREF_NAME, Context.MODE_PRIVATE)
        val working = WorkingMode.fromName(prefs.getString(MainActivity.KEY_WORKING_MODE, null))
        val started = try {
            when (working) {
                WorkingMode.SHIZUKU, WorkingMode.VPN -> startShizuku(context, currentTask)
                WorkingMode.LADB -> startDaemon(context, currentTask)
                WorkingMode.ROOT -> RootForegroundWatchSession.start(
                    PerUidFirewall.extractHelperDex(context).absolutePath
                ) { line -> dispatch(line, currentTask) }
            }
        } catch (t: Throwable) {
            Log.w(TAG, "Foreground watch failed to start", t)
            false
        }
        mode = working.takeIf { started }
        isActive = started
        started
    }

    fun stop() {
        generation.incrementAndGet()
        isActive = false
        when (mode) {
            WorkingMode.SHIZUKU, WorkingMode.VPN -> runCatching { ShizukuUserServiceManager.peek()?.stopForegroundWatch() }
            WorkingMode.LADB -> {
                runCatching { socket?.close() }
                socket = null
                reader = null
            }
            WorkingMode.ROOT -> RootForegroundWatchSession.stop()
            null -> Unit
        }
        shizukuListener = null
        mode = null
    }

    fun invalidateShizuku() {
        if (mode == WorkingMode.SHIZUKU || mode == WorkingMode.VPN) {
            generation.incrementAndGet()
            isActive = false
            mode = null
            shizukuListener = null
        }
    }

    private suspend fun startShizuku(context: Context, onTask: (String) -> Unit): Boolean {
        if (!Shizuku.pingBinder()) return false
        val service = ShizukuUserServiceManager.obtain(context) ?: return false
        val listener = object : IShizuWallForegroundListener.Stub() {
            override fun onForegroundTask(task: String?) {
                dispatch(task, onTask)
            }
        }
        shizukuListener = listener
        service.startForegroundWatch(listener)
        return true
    }

    private fun startDaemon(context: Context, onTask: (String) -> Unit): Boolean {
        val opened = PersistentDaemonManager(context).openStreamingCommand(WATCH_COMMAND)
        socket = opened
        reader = Thread {
            try {
                opened.getInputStream().bufferedReader().forEachLine { dispatch(it, onTask) }
            } catch (_: Exception) {
            } finally {
                if (socket === opened) {
                    isActive = false
                    runCatching { opened.close() }
                }
            }
        }.apply {
            isDaemon = true
            start()
        }
        return true
    }

    private fun dispatch(line: String?, onTask: (String) -> Unit) {
        val value = line?.trim().orEmpty()
        if (value.isEmpty() || value == KEEPALIVE) return
        if (value.startsWith("Error", ignoreCase = true)) {
            Log.w(TAG, "Foreground watch helper stopped: $value")
            isActive = false
            onTask("") // Revoke temporary access when foreground evidence is lost.
            return
        }
        onTask(ForegroundTaskProbe.parse(value).orEmpty())
    }
}
