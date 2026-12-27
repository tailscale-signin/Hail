package com.aistra.hail.firewall.shizuku

import com.aistra.hail.firewall.daemon.SystemDaemon
import com.aistra.hail.firewall.firewall.FirewallBackendReply
import com.aistra.hail.firewall.shell.ShellExecutor
import java.util.concurrent.CancellationException
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.runInterruptible
import com.aistra.hail.firewall.shell.ShellResult
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import rikka.shizuku.Shizuku
import rikka.shizuku.ShizukuRemoteProcess

class ShizukuShellExecutor : ShellExecutor {
    companion object {
        // A timed-out read-only Binder call may not be interruptible. Do not
        // admit another fallback until the actual previous worker has exited.
        private val compatibilityWorkerActive = AtomicBoolean(false)

        private val SHIZUKU_NEW_PROCESS_METHOD by lazy {
            Shizuku::class.java.getDeclaredMethod(
                "newProcess",
                Array<String>::class.java,
                Array<String>::class.java,
                String::class.java
            ).apply { isAccessible = true }
        }
    }

    /**
     * Use the retained helper for normal reads, then the fixed read-only
     * compatibility path only for a typed format refusal. No new helper is bound.
     */
    suspend fun readFirewallSnapshot(service: IShizuWallUserService): String = withContext(Dispatchers.IO) {
        val original = FirewallBackendReply.requireText(service.firewallSnapshot, "Shizuku firewall snapshot")
        if (original.startsWith("Error") &&
            ("[SNAPSHOT_MAP_FORMAT]" in original || "[SNAPSHOT_CONFIG_FORMAT]" in original)) {
            compatibilitySnapshot(service)
        } else original
    }

    private suspend fun compatibilitySnapshot(service: IShizuWallUserService): String =
        withContext(Dispatchers.IO) {
            if (!compatibilityWorkerActive.compareAndSet(false, true)) {
                return@withContext "Error: previous read-only snapshot worker still active [SNAPSHOT_COMPAT_BUSY]"
            }
            var worker: FutureTask<String>? = null
            var started = false
            try {
                val server = checkNotNull(Shizuku.getBinder())
                val reader = ShizukuSnapshotRuleReader(server)
                val helper = service.asBinder()
                val task = FutureTask<String> {
                    var child: ShizukuRemoteProcess? = null
                    try {
                        reader.checkAuthorization()
                        check(helper.pingBinder()) { "Retained helper disconnected" }
                        val process = SHIZUKU_NEW_PROCESS_METHOD.invoke(null,
                            arrayOf("/system/bin/sh", "-c", "exec /system/bin/dumpsys -t 5 connectivity trafficcontroller 2>&1"),
                            null, null) as? ShizukuRemoteProcess
                            ?: return@FutureTask "Error: read-only snapshot process unavailable [SNAPSHOT_COMPAT_CAPTURE]"
                        child = process
                        val dump = StringBuilder()
                        val buffer = CharArray(8192)
                        process.inputStream.bufferedReader().use { input ->
                            while (true) {
                                if (Thread.currentThread().isInterrupted) throw InterruptedException()
                                val count = input.read(buffer)
                                if (count < 0) break
                                if (dump.length + count > 1024 * 1024) {
                                    return@FutureTask "Error: read-only snapshot exceeded output limit [SNAPSHOT_TOO_LARGE]"
                                }
                                dump.append(buffer, 0, count)
                            }
                        }
                        val code = process.waitFor()
                        // Never query individual UIDs from a failed/truncated capture.
                        if (code != 0) {
                            val failed = SystemDaemon.normalizeTrafficSnapshot(dump.toString(), android.os.Build.VERSION.SDK_INT)
                            return@FutureTask if (failed.contains("[SNAPSHOT_PERMISSION]") ||
                                failed.contains("[SNAPSHOT_TIMEOUT]") || failed.contains("[SNAPSHOT_SERVICE_MISSING]")) failed
                                else "Error: read-only snapshot process failed [SNAPSHOT_PROCESS_EXIT]"
                        }
                        // Include all parsing and privileged readback in the same bounded attempt.
                        // The direct reader is independent of the retained helper's old mutation-oriented UID guard.
                        val normalized = SystemDaemon.normalizeTrafficSnapshot(dump.toString(),
                            android.os.Build.VERSION.SDK_INT, reader)
                        reader.checkAuthorization()
                        check(helper.pingBinder()) { "Retained helper disconnected" }
                        normalized
                    } finally {
                        // Only the read-only subprocess created by this attempt is destroyed.
                        try { child?.destroy() }
                        catch (_: Exception) { android.util.Log.w("HailSnapshot", "Snapshot process cleanup failed") }
                    }
                }
                worker = task
                Thread({
                    try { task.run() } finally { compatibilityWorkerActive.set(false) }
                }, "hail-shizuku-snapshot-read").apply { isDaemon = true; start() }
                started = true
                runInterruptible { task.get(9, TimeUnit.SECONDS) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: InterruptedException) {
                Thread.currentThread().interrupt()
                throw CancellationException("Snapshot capture interrupted").apply { initCause(e) }
            } catch (_: TimeoutException) {
                "Error: read-only snapshot timed out [SNAPSHOT_TIMEOUT]"
            } catch (_: Exception) {
                "Error: read-only snapshot capture failed [SNAPSHOT_COMPAT_CAPTURE]"
            } finally {
                worker?.cancel(true)
                if (!started) compatibilityWorkerActive.set(false)
            }
        }

    override suspend fun exec(command: String): ShellResult {
        return withContext(Dispatchers.IO) {
            try {
                val process = SHIZUKU_NEW_PROCESS_METHOD.invoke(
                    null,
                    arrayOf("/system/bin/sh", "-c", command),
                    null,
                    null
                ) as? ShizukuRemoteProcess ?: return@withContext ShellResult(-1, "", "no-process")

                val stdout = process.inputStream.bufferedReader().use { it.readText() }
                val stderr = process.errorStream.bufferedReader().use { it.readText() }
                process.outputStream.close()
                val exitCode = process.waitFor()
                process.destroy()
                ShellResult(exitCode, stdout, stderr)
            } catch (e: Exception) {
                ShellResult(-1, "", e.message ?: "")
            }
        }
    }
}
