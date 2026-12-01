package com.aistra.hail.firewall.daemon

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

class AdbDaemonBootstrap(private val context: Context) {

    private val identity = DaemonIdentity(context)

    companion object {
        const val SCRIPT_NAME = "hail_firewall_adb_setup.sh"
        private const val DEX_NAME = "daemon.dex"
    }

    suspend fun stage(): String = buildCommand(stageScript())

    internal suspend fun stageScript(): String = withContext(Dispatchers.IO) {
        val cacheDir = context.externalCacheDir ?: context.cacheDir
        val dexFile = File(cacheDir, "${identity.stem}-$DEX_NAME")
        context.assets.open("daemon.bin").use { input ->
            dexFile.outputStream().use { output -> input.copyTo(output) }
        }
        dexFile.setReadable(true, false)

        val token = PersistentDaemonManager(context).token()
        val scriptFile = File(cacheDir, SCRIPT_NAME)
        scriptFile.writeText(buildScript(dexFile.absolutePath, token))
        scriptFile.setReadable(true, false)
        scriptFile.setExecutable(true, false)

        scriptFile.absolutePath
    }

    fun buildCommand(scriptPath: String): String = "adb shell sh ${DaemonIdentity.quote(scriptPath)}"

    private fun buildScript(dexSource: String, token: String): String = """
        #!/system/bin/sh
        DEX_SRC=${DaemonIdentity.quote(dexSource)}
        DEX="${identity.remoteBase}.dex"
        TOKEN_FILE="${identity.remoteBase}.token"
        PID_FILE="${identity.remoteBase}.pid"
        LOG_FILE="${identity.remoteBase}.log"
        LOCK_DIR="${identity.remoteBase}.setup-lock"
        PATTERN='${identity.stem.replace(".", "\\.")}'
        umask 077

        if [ "${'$'}(id -u)" != "2000" ]; then
            echo "Run this as the shell user (plain 'adb shell'), not as root."
            exit 1
        fi
        if ! mkdir "${'$'}LOCK_DIR" 2>/dev/null; then
            echo "HAIL_DAEMON_LOCKED"
            exit 1
        fi
        trap 'rm -f "${'$'}DEX.pending" "${'$'}TOKEN_FILE.pending"; rmdir "${'$'}LOCK_DIR" 2>/dev/null' EXIT
        pgrep -f -x "${'$'}PATTERN" >/dev/null 2>&1
        case "${'$'}?" in
            0) echo "HAIL_DAEMON_PRESENT"; exit 0 ;;
            1) ;;
            *) echo "HAIL_DAEMON_PROCESS_UNKNOWN"; exit 1 ;;
        esac

        if [ ! -s "${'$'}DEX_SRC" ]; then
            echo "ERROR: ${'$'}DEX_SRC not found. Open Hail Firewall LADB setup once, then retry."
            exit 1
        fi

        cat "${'$'}DEX_SRC" > "${'$'}DEX.pending" || exit 1
        printf '%s' '$token' > "${'$'}TOKEN_FILE.pending" || exit 1
        chmod 600 "${'$'}TOKEN_FILE.pending" || exit 1
        chmod 500 "${'$'}DEX.pending" || exit 1
        mv -f "${'$'}DEX.pending" "${'$'}DEX" || exit 1
        mv -f "${'$'}TOKEN_FILE.pending" "${'$'}TOKEN_FILE" || exit 1

        # Preserve logs and never terminate a running helper.
        touch "${'$'}LOG_FILE" || exit 1
        nohup env HAIL_FIREWALL_PORT=${identity.port} HAIL_FIREWALL_TOKEN_PATH="${'$'}TOKEN_FILE" CLASSPATH="${'$'}DEX" /system/bin/app_process /system/bin --nice-name=${identity.stem} \
            com.aistra.hail.firewall.daemon.SystemDaemon >> "${'$'}LOG_FILE" 2>&1 &
        PID=${'$'}!
        echo "${'$'}PID" > "${'$'}PID_FILE"
        sleep 2

        if [ -d "/proc/${'$'}PID" ]; then
            echo "HAIL_DAEMON_START_ACCEPTED"
            exit 0
        else
            echo "HAIL_DAEMON_START_FAILED"
            exit 1
        fi
    """.trimIndent()
}
