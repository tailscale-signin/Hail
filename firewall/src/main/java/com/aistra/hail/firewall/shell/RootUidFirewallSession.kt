package com.aistra.hail.firewall.shell

import android.util.Log
import java.io.BufferedReader
import java.io.BufferedWriter
import java.io.OutputStreamWriter
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

object RootUidFirewallSession {

    private const val TAG = "RootUidFirewall"
    private const val COMMAND_TIMEOUT_MS = 20_000L
    private const val OPEN_TIMEOUT_MS = 20_000L
    private const val SERVER_COMMAND = "fw-uid-server"

    private val lock = Mutex()

    @Volatile
    private var session: Session? = null

    suspend fun execute(dexPath: String, command: String): String? = withContext(Dispatchers.IO) {
        lock.withLock {
            val existing = session?.takeIf { it.isAlive }
            // Do not terminate an old live helper solely because a new asset is available.
            if (existing != null && existing.dexPath != dexPath) {
                return@withLock "Error: live root helper differs from bundled asset; finish recovery first [ROOT_HELPER_VERSION]"
            }
            val active = existing ?: Session.open(dexPath)?.also { session = it }
            if (active == null) {
                Log.w(TAG, "root uid helper did not report READY within ${OPEN_TIMEOUT_MS}ms")
                return@withLock "Error: root helper failed to start [ROOT_HELPER_START]"
            }
            // One dispatch only. The ownership journal and next fresh read govern recovery.
            active.execute(command)
        }
    }

    fun shutdown() {
        session?.close()
        session = null
    }

    private class Session(
        val dexPath: String,
        private val process: Process,
        private val stdin: BufferedWriter,
        private val output: LinkedBlockingQueue<String>
    ) {
        val isAlive: Boolean get() = process.isAlive

        private val exchange = RootCommandExchange(
            send = { command ->
                stdin.write(command)
                stdin.write('\n'.code)
                stdin.flush()
            },
            receive = { poll() }
        )

        fun execute(command: String): String = exchange.execute(command)

        fun close() {
            try {
                stdin.write("exit\n")
                stdin.flush()
                stdin.close()
            } catch (_: Exception) {
            }
            process.destroy()
        }

        private fun poll(timeoutMs: Long = COMMAND_TIMEOUT_MS): String? {
            val deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeoutMs)
            while (true) {
                val remaining = deadline - System.nanoTime()
                if (remaining <= 0) return null
                output.poll(remaining.coerceAtMost(TimeUnit.MILLISECONDS.toNanos(500L)), TimeUnit.NANOSECONDS)?.let { return it }
                if (!process.isAlive) return null
            }
        }

        companion object {
            fun open(dexPath: String): Session? {
                return try {
                    val process = ProcessBuilder("su").start()
                    val output = LinkedBlockingQueue<String>()
                    pump(process.inputStream.bufferedReader(), output)
                    // Drain stderr without retaining unbounded, potentially sensitive text.
                    pump(process.errorStream.bufferedReader(), null)
                    val session = Session(
                        dexPath,
                        process,
                        BufferedWriter(OutputStreamWriter(process.outputStream)),
                        output
                    )
                    session.stdin.write(
                        "CLASSPATH=$dexPath app_process / " +
                            "com.aistra.hail.firewall.daemon.SystemDaemon $SERVER_COMMAND\n"
                    )
                    session.stdin.flush()
                    if (session.poll(OPEN_TIMEOUT_MS) != "READY") {
                        session.close()
                        null
                    } else {
                        session
                    }
                } catch (_: Exception) {
                    null
                }
            }

            private fun pump(reader: BufferedReader, output: LinkedBlockingQueue<String>?) {
                Thread {
                    try {
                        reader.forEachLine { output?.put(it) }
                    } catch (_: Exception) {
                    }
                }.apply {
                    isDaemon = true
                    start()
                }
            }
        }
    }
}
