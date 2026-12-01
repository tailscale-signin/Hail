package com.aistra.hail.firewall.shizuku

import com.aistra.hail.firewall.daemon.SystemDaemon
import com.aistra.hail.firewall.firewall.FirewallBackendReply
import com.aistra.hail.firewall.shell.ShellExecutor
import java.util.concurrent.CancellationException
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import com.aistra.hail.firewall.shell.ShellResult
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import rikka.shizuku.Shizuku
import rikka.shizuku.ShizukuRemoteProcess

class ShizukuShellExecutor : ShellExecutor {
    companion object {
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
     * A daemon may survive an app update with the old parser, especially when
     * automatic freeze protection is pending. Re-read only the fixed Android
     * dump through authorized Shizuku; use the new local parser with the same
     * live helper's read-only getters. Never stop/rebind the helper to parse.
     * Raw dump text is kept in memory and is never returned to the UI or logs.
     */
    internal suspend fun compatibilitySnapshot(service: IShizuWallUserService): String =
        withContext(Dispatchers.IO) {
            var child: ShizukuRemoteProcess? = null
            var worker: FutureTask<Pair<Int, String>>? = null
            try {
                val process = SHIZUKU_NEW_PROCESS_METHOD.invoke(null,
                    arrayOf("/system/bin/sh", "-c", "exec /system/bin/dumpsys -t 5 connectivity trafficcontroller 2>&1"),
                    null, null) as? ShizukuRemoteProcess
                    ?: return@withContext "Error: read-only snapshot process unavailable [SNAPSHOT_COMPAT_CAPTURE]"
                child = process
                val task = FutureTask {
                    val dump = StringBuilder()
                    val buffer = CharArray(8192)
                    process.inputStream.bufferedReader().use { reader ->
                        while (true) {
                            val count = reader.read(buffer)
                            if (count < 0) break
                            check(dump.length + count <= 1024 * 1024) { "Snapshot output limit" }
                            dump.append(buffer, 0, count)
                        }
                    }
                    process.waitFor() to dump.toString()
                }
                worker = task
                Thread(task, "hail-shizuku-snapshot-read").apply { isDaemon = true; start() }
                val (code, dump) = task.get(9, TimeUnit.SECONDS)
                // Parse textual transport failures even if dumpsys exits zero.
                val normalized = SystemDaemon.normalizeTrafficSnapshot(dump, android.os.Build.VERSION.SDK_INT) { chain, uid ->
                    FirewallBackendReply.rule(service.getUidFirewallRule(chain, uid))
                }
                if (code != 0 && normalized.startsWith("OK ")) {
                    "Error: read-only snapshot process failed [SNAPSHOT_PROCESS_EXIT]"
                } else normalized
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
                // This is only the newly created read-only dumpsys subprocess.
                runCatching { child?.destroy() }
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
