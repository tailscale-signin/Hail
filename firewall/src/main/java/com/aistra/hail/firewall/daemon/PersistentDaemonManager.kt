package com.aistra.hail.firewall.daemon

import android.content.Context
import android.util.Log
import com.aistra.hail.firewall.ladb.LadbManager
import com.aistra.hail.firewall.firewall.ForegroundTaskWatcher
import com.aistra.hail.firewall.firewall.PerUidFirewall
import com.aistra.hail.firewall.ui.MainActivity
import com.aistra.hail.firewall.utils.FirewallUtils
import com.aistra.hail.firewall.utils.FreezeFirewall
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.net.InetSocketAddress
import java.net.Socket
import java.util.concurrent.CancellationException

class PersistentDaemonManager(private val context: Context) {

    companion object {
        private const val TAG = "PersistentDaemonManager"
        private const val CONNECT_TIMEOUT_MS = 2000
        
        private val connectionMutex = Mutex()
        private val lifecycleMutex = Mutex()
    }
    
    private val identity = DaemonIdentity(context)
    fun token(): String = identity.token()
    fun regenerateToken(): String = identity.rotateToken()

    suspend fun installDaemon(onProgress: (String) -> Unit): Boolean = withContext(Dispatchers.IO) {
        lifecycleMutex.withLock {
            try {
                if (isDaemonRunning()) {
                    onProgress("Existing authenticated daemon retained")
                    return@withLock true
                }
                if (endpointOccupied()) {
                    onProgress("Unverified listening daemon retained [LADB_ENDPOINT_OCCUPIED]")
                    return@withLock false
                }
                val ladb = LadbManager.getInstance(context)
                if (!ladb.connect()) {
                    onProgress("LADB not connected. Please pair first.")
                    return@withLock false
                }
                // Start-only script; no credential rotation, forced stop, or live DEX overwrite.
                val staged = AdbDaemonBootstrap(context).stageScript()
                val result = ladb.execShell("sh ${DaemonIdentity.quote(staged)}")
                // ADB shell's local exit status is not proof of remote startup.
                var running = isDaemonRunning()
                repeat(2) {
                    if (!running) {
                        delay(500)
                        running = isDaemonRunning()
                    }
                }
                onProgress(when {
                    running -> "Daemon authenticated and responding"
                    result.stdout.contains("HAIL_DAEMON_PRESENT") -> "Existing daemon retained; authentication could not be confirmed"
                    result.stdout.contains("HAIL_DAEMON_LOCKED") -> "Daemon setup is already running or requires review"
                    else -> "Daemon start not verified; existing state was not forcibly replaced"
                })
                running
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                Log.w(TAG, "Daemon start failed: ${failure.javaClass.simpleName}")
                onProgress("Daemon setup failed [LADB_SETUP_FAILED]")
                false
            }
        }
    }

    private fun endpointOccupied(): Boolean = try {
        Socket().use { it.connect(InetSocketAddress("127.0.0.1", identity.port), 400) }
        true
    } catch (_: java.net.ConnectException) {
        false
    } catch (_: Exception) {
        true // An uncertain endpoint must not be replaced.
    }

    /** Only an authenticated, lifecycle-aware daemon can accept idle shutdown. */
    suspend fun stopDaemon(): String? = withContext(Dispatchers.IO) {
        FirewallUtils.stateLock.withLock {
            PerUidFirewall.withMutationLock {
                lifecycleMutex.withLock {
                    val recoveryPending = runCatching {
                        val prefs = context.getSharedPreferences(MainActivity.PREF_NAME, Context.MODE_PRIVATE)
                        FirewallUtils.loadFirewallEnabled(prefs) || prefs.getBoolean(MainActivity.KEY_FIREWALL_ENABLED, false) ||
                            FreezeFirewall.tracked(context).isNotEmpty() ||
                            PerUidFirewall.hasRecoveryState(context) || ForegroundTaskWatcher.isActive
                    }.getOrDefault(true)
                    when {
                        recoveryPending -> "Firewall protection or recovery is pending; daemon retained [LADB_STOP_RECOVERY]"
                        !DaemonProtocol.isCurrent(executeCommand(DaemonProtocol.INFO_COMMAND)) ->
                            "Daemon lifecycle capability not verified; existing helper retained [LADB_STOP_LEGACY]"
                        !DaemonProtocol.stopAccepted(executeCommand(DaemonProtocol.STOP_COMMAND)) ->
                            "Daemon did not confirm idle shutdown; existing state retained [LADB_STOP_UNCONFIRMED]"
                        else -> null
                    }
                }
            }
        }
    }

    fun isDaemonRunning(): Boolean {
        // Authenticate a bounded ping; a listening unrelated process is not our backend.
        val executor = java.util.concurrent.Executors.newSingleThreadExecutor()
        return try {
            executor.submit<Boolean> {
                runCatching {
                    Socket().use { socket ->
                        socket.connect(InetSocketAddress("127.0.0.1", identity.port), 400)
                        socket.soTimeout = 400
                        val credential = identity.existingToken() ?: return@use false
                        socket.getOutputStream().bufferedWriter().apply {
                            write("$credential\nping\n")
                            flush()
                        }
                        socket.shutdownOutput()
                        socket.getInputStream().bufferedReader().readLine()?.trim() == "pong"
                    }
                }.getOrDefault(false)
            }.get(950, java.util.concurrent.TimeUnit.MILLISECONDS)
        } catch (_: Exception) { false }
        finally { executor.shutdownNow() }
    }

    fun openStreamingCommand(command: String): Socket {
        val credential = identity.existingToken() ?: error("Daemon credential unavailable")
        val socket = Socket()
        try {
            socket.connect(InetSocketAddress("127.0.0.1", identity.port), CONNECT_TIMEOUT_MS)
            socket.soTimeout = 0
            val output = socket.getOutputStream().bufferedWriter()
            output.write("$credential\n")
            output.write("$command\n")
            output.flush()
            return socket
        } catch (failure: Exception) {
            runCatching { socket.close() }.onFailure { if (it !== failure) failure.addSuppressed(it) }
            throw failure
        }
    }

    suspend fun executeCommand(command: String): String = connectionMutex.withLock {
        withContext(Dispatchers.IO) {
            var dispatched = false
            try {
                val credential = identity.existingToken()
                    ?: return@withContext "Error: daemon credential unavailable [LADB_AUTH_MISSING]"
                Socket().use { socket ->
                    socket.connect(InetSocketAddress("127.0.0.1", identity.port), CONNECT_TIMEOUT_MS)
                    socket.soTimeout = DaemonProtocol.timeoutMs(command)
                    val output = socket.getOutputStream().bufferedWriter()
                    val input = socket.getInputStream().bufferedReader()

                    // Delivery is uncertain once writing starts. Never replay a mutation
                    // just because the response was lost.
                    dispatched = true
                    output.write("$credential\n$command\n")
                    output.flush()
                    socket.shutdownOutput()

                    val result = if (command.startsWith("fw-")) {
                        val buffer = CharArray(4096)
                        val text = StringBuilder()
                        while (true) {
                            val count = input.read(buffer)
                            if (count < 0) break
                            if (text.length + count > DaemonProtocol.MAX_TYPED_REPLY) {
                                return@withContext if (DaemonProtocol.isReadOnly(command))
                                    "Error: daemon reply exceeded limit [LADB_REPLY_TOO_LARGE]"
                                else "Error: daemon mutation reply exceeded limit ${DaemonProtocol.UNCERTAIN}"
                            }
                            text.append(buffer, 0, count)
                        }
                        text.toString()
                    } else input.readText()
                    if (result.isBlank() && !DaemonProtocol.isReadOnly(command))
                        return@withContext "Error: daemon command reply missing ${DaemonProtocol.UNCERTAIN}"
                    Log.d(TAG, "Daemon reply received (${result.length} characters)")
                    result
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                Log.w(TAG, "Daemon transport failure: ${failure.javaClass.simpleName}")
                when {
                    dispatched && !DaemonProtocol.isReadOnly(command) ->
                        "Error: daemon command outcome uncertain ${DaemonProtocol.UNCERTAIN}"
                    failure is java.net.SocketTimeoutException ->
                        "Error: daemon read timed out [LADB_READ_TIMEOUT]"
                    failure is java.net.ConnectException ->
                        "Error: Daemon not responding - connection refused"
                    else -> "Error: Daemon not responding - transport unavailable"
                }
            }
        }
    }

    suspend fun readRecentDaemonLogs(maxLines: Int = 20): String? = withContext(Dispatchers.IO) {
        val ladb = LadbManager.getInstance(context)
        if (!ladb.isConnected()) {
            return@withContext null
        }

        val result = ladb.execShell("tail -${maxLines.coerceIn(1, 200)} ${identity.remoteBase}.log 2>/dev/null")
        val logs = result.stdout.ifBlank { result.stderr }.trim()
        return@withContext logs.ifBlank { null }
    }

}
