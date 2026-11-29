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

    suspend fun stage(): String = withContext(Dispatchers.IO) {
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

        buildCommand(scriptFile.absolutePath)
    }

    fun buildCommand(scriptPath: String): String = "adb shell sh ${DaemonIdentity.quote(scriptPath)}"

    private fun buildScript(dexSource: String, token: String): String = """
        #!/system/bin/sh
        DEX_SRC="$dexSource"
        DEX="${identity.remoteBase}.dex"
        TOKEN_FILE="${identity.remoteBase}.token"
        PID_FILE="${identity.remoteBase}.pid"
        LOG_FILE="${identity.remoteBase}.log"

        if [ "${'$'}(id -u)" = "0" ]; then
            echo "Run this as the shell user (plain 'adb shell'), not as root."
            exit 1
        fi

        if [ ! -s "${'$'}DEX_SRC" ]; then
            echo "ERROR: ${'$'}DEX_SRC not found. Open Hail Firewall LADB setup once, then retry."
            exit 1
        fi

        cat "${'$'}DEX_SRC" > "${'$'}DEX" || exit 1
        printf '%s' '$token' > "${'$'}TOKEN_FILE" || exit 1
        chmod 600 "${'$'}TOKEN_FILE"
        chmod 700 "${'$'}DEX"

        # Match only this package/user's process name; never kill a reused PID.
        pkill -f -x '${identity.stem.replace(".", "\\.")}' 2>/dev/null
        sleep 1

        : > "${'$'}LOG_FILE"
        nohup env HAIL_FIREWALL_PORT=${identity.port} HAIL_FIREWALL_TOKEN_PATH="${'$'}TOKEN_FILE" CLASSPATH="${'$'}DEX" /system/bin/app_process /system/bin --nice-name=${identity.stem} \
            com.aistra.hail.firewall.daemon.SystemDaemon >> "${'$'}LOG_FILE" 2>&1 &
        PID=${'$'}!
        echo "${'$'}PID" > "${'$'}PID_FILE"
        sleep 2

        if [ -d "/proc/${'$'}PID" ]; then
            echo "Hail Firewall daemon started (pid ${'$'}PID). You can close this shell."
            exit 0
        else
            echo "Hail Firewall daemon failed to start:"
            cat "${'$'}LOG_FILE"
            exit 1
        fi
    """.trimIndent()
}
