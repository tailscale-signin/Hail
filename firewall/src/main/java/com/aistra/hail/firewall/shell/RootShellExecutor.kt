package com.aistra.hail.firewall.shell

import java.io.BufferedReader
import java.io.BufferedWriter
import java.io.OutputStreamWriter
import java.util.UUID
import java.util.concurrent.FutureTask
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

class RootShellExecutor : ShellExecutor {

    companion object {
        private const val COMMAND_TIMEOUT_MS = 20_000L

        private val lock = Mutex()

        @Volatile
        private var session: Session? = null

        fun hasRootAccess(): Boolean = try {
            probeIdentity(ProcessBuilder("su", "-c", "id").redirectErrorStream(true).start(), 10_000L)
        } catch (_: Exception) {
            false
        }

        // Process.waitFor(timeout) requires API 26. Bound the complete exchange, including
        // waiting for EOF, even when a permission prompt leaves the pipe open indefinitely.
        internal fun probeIdentity(process: Process, timeoutMs: Long): Boolean {
            val task = FutureTask<Boolean> {
                val bytes = ByteArray(4097)
                var count = 0
                val input = process.inputStream
                while (count < bytes.size) {
                    val read = input.read(bytes, count, bytes.size - count)
                    if (read < 0) break
                    count += read
                }
                if (count == bytes.size) return@FutureTask false
                val identity = String(bytes, 0, count, Charsets.UTF_8).trim()
                process.waitFor() == 0 && identity.lineSequence().count() == 1 &&
                    Regex("""uid=0(?:\([^()\s]+\))?(?:[ \t]+.*)?""").matches(identity) &&
                    !Regex("""[ \t]uid=""").containsMatchIn(identity)
            }
            return try {
                process.outputStream.close()
                Thread(task, "Hail-root-identity").apply { isDaemon = true; start() }
                task.get(timeoutMs, TimeUnit.MILLISECONDS)
            } catch (_: InterruptedException) {
                Thread.currentThread().interrupt()
                false
            } catch (_: Exception) {
                false
            } finally {
                task.cancel(true)
                try { process.destroy() } catch (_: Exception) { /* Already released. */ }
                try { process.inputStream.close() } catch (_: Exception) { /* Already released. */ }
                try { process.errorStream.close() } catch (_: Exception) { /* Already released. */ }
            }
        }

        fun shutdown() {
            session?.close()
            session = null
            RootUidFirewallSession.shutdown()
        }

        private fun execOneShot(command: String): ShellResult {
            return try {
                val process = ProcessBuilder("su", "-c", command).start()
                val stdout = process.inputStream.bufferedReader().use { it.readText() }
                val stderr = process.errorStream.bufferedReader().use { it.readText() }
                val exitCode = process.waitFor()
                process.destroy()
                ShellResult(exitCode, stdout, stderr)
            } catch (e: Exception) {
                ShellResult(-1, "", e.message ?: "")
            }
        }
    }

    override suspend fun exec(command: String): ShellResult = withContext(Dispatchers.IO) {
        lock.withLock {
            val active = session?.takeIf { it.isAlive } ?: Session.open()?.also { session = it }
            if (active == null) return@withLock execOneShot(command)

            val result = active.run(command)
            if (result != null) return@withLock result

            active.close()
            session = null
            execOneShot(command)
        }
    }

    private class Session(
        private val process: Process,
        private val stdin: BufferedWriter,
        private val stdout: LinkedBlockingQueue<String>,
        private val stderr: LinkedBlockingQueue<String>,
        private val token: String
    ) {

        private var sequence = 0L

        val isAlive: Boolean get() = process.isAlive

        fun run(command: String): ShellResult? {
            val marker = "$token-${sequence++}"
            stdout.clear()
            stderr.clear()
            try {
                stdin.write(command)
                stdin.write("\n__sw_rc=\$?\n")
                stdin.write("echo $marker \$__sw_rc\n")
                stdin.write("echo $marker 1>&2\n")
                stdin.flush()
            } catch (_: Exception) {
                return null
            }

            val deadline = System.currentTimeMillis() + COMMAND_TIMEOUT_MS
            val out = StringBuilder()
            var exitCode = -1
            while (true) {
                val line = poll(stdout, deadline) ?: return null
                if (line.startsWith(marker)) {
                    exitCode = line.removePrefix(marker).trim().toIntOrNull() ?: -1
                    break
                }
                out.append(line).append('\n')
            }

            val err = StringBuilder()
            while (true) {
                val line = poll(stderr, deadline) ?: return null
                if (line.startsWith(marker)) break
                err.append(line).append('\n')
            }

            return ShellResult(exitCode, out.toString(), err.toString())
        }

        private fun poll(queue: LinkedBlockingQueue<String>, deadline: Long): String? {
            while (true) {
                val remaining = deadline - System.currentTimeMillis()
                if (remaining <= 0) return null
                val line = queue.poll(remaining.coerceAtMost(500L), TimeUnit.MILLISECONDS)
                if (line != null) return line
                if (!process.isAlive) return null
            }
        }

        fun close() {
            try {
                stdin.write("exit\n")
                stdin.flush()
                stdin.close()
            } catch (_: Exception) {
            }
            process.destroy()
        }

        companion object {
            fun open(): Session? {
                return try {
                    val process = ProcessBuilder("su").start()
                    val stdout = LinkedBlockingQueue<String>()
                    val stderr = LinkedBlockingQueue<String>()
                    pump(process.inputStream.bufferedReader(), stdout)
                    pump(process.errorStream.bufferedReader(), stderr)
                    val session = Session(
                        process,
                        BufferedWriter(OutputStreamWriter(process.outputStream)),
                        stdout,
                        stderr,
                        "__SW_" + UUID.randomUUID().toString().replace("-", "")
                    )
                    val probe = session.run("id")
                    if (probe == null || !probe.success || !probe.stdout.contains("uid=0")) {
                        session.close()
                        null
                    } else {
                        session
                    }
                } catch (_: Exception) {
                    null
                }
            }

            private fun pump(reader: BufferedReader, queue: LinkedBlockingQueue<String>) {
                Thread {
                    try {
                        reader.forEachLine { queue.put(it) }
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
