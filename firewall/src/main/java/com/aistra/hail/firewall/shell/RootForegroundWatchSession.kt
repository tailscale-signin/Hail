package com.aistra.hail.firewall.shell

import android.util.Log
import java.io.BufferedWriter
import java.io.OutputStreamWriter

object RootForegroundWatchSession {

    private const val TAG = "RootForegroundWatch"
    private const val WATCH_COMMAND = "fg-watch"

    private class Session(val owner: Any, val process: Process)
    private val sessionLock = Any()
    private var session: Session? = null

    fun start(dexPath: String, owner: Any, observeOnly: Boolean = false, onLine: (String) -> Unit): Boolean = synchronized(sessionLock) {
        stopLocked()
        var created: Session? = null
        try {
            val started = ProcessBuilder("su").start()
            val current = Session(owner, started)
            created = current
            session = current
            BufferedWriter(OutputStreamWriter(started.outputStream)).apply {
                val command = if (observeOnly) "fg-observe" else WATCH_COMMAND
                write(
                    "CLASSPATH=$dexPath exec app_process / " +
                        "com.aistra.hail.firewall.daemon.SystemDaemon $command\n"
                )
                flush()
            }
            Thread {
                try {
                    started.inputStream.bufferedReader().forEachLine(onLine)
                } catch (_: Exception) {
                } finally {
                    val notify = synchronized(sessionLock) {
                        if (session !== current) false
                        else { session = null; true }
                    }
                    // Only this reader's process is closed, even if a replacement is live.
                    runCatching { started.destroy() }.onFailure {
                        android.util.Log.w("HailFirewall", "Could not stop the foreground watcher process")
                    }
                    if (notify) onLine("Error: root foreground stream ended [WATCHER_STREAM_CLOSED]")
                }
            }.apply {
                isDaemon = true
                start()
            }
            true
        } catch (_: Throwable) {
            Log.w(TAG, "Failed to start root foreground watch")
            if (session === created) session = null
            runCatching { created?.process?.destroy() }.onFailure {
                android.util.Log.w("HailFirewall", "Could not stop the foreground watcher process")
            }
            false
        }
    }

    fun stop(owner: Any? = null) = synchronized(sessionLock) { stopLocked(owner) }

    private fun stopLocked(owner: Any? = null) {
        val current = session ?: return
        if (owner != null && current.owner !== owner) return
        session = null
        current.process.destroy()
    }
}
