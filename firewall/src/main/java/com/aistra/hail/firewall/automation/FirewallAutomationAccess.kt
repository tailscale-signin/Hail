package com.aistra.hail.firewall.automation

import android.content.Context
import android.util.AtomicFile
import org.json.JSONObject
import java.io.File
import java.security.SecureRandom

/** Per-install capability. Never put this file in preferences, backups, diagnostics or logs. */
object FirewallAutomationAccess {
    private const val FILE_NAME = "hail-firewall-automation.json"
    private class State(val enabled: Boolean, val token: String?)

    @Synchronized
    fun isEnabled(context: Context): Boolean = load(context).enabled

    @Synchronized
    fun isAuthorized(context: Context, supplied: String?): Boolean {
        val state = load(context)
        return FirewallAutomationPolicy.authorizes(state.enabled, state.token, supplied)
    }

    @Synchronized
    fun setEnabled(context: Context, enabled: Boolean) {
        val current = load(context)
        save(context, State(enabled, current.token ?: if (enabled) newToken() else null))
    }

    @Synchronized
    fun rotate(context: Context) {
        save(context, State(load(context).enabled, newToken()))
    }

    /** Called only from a user-initiated reveal/copy action in the non-exported settings UI. */
    @Synchronized
    fun tokenForUserRequest(context: Context): String? = load(context).let { if (it.enabled) it.token else null }

    @Synchronized
    fun reset(context: Context) = store(context).delete()

    private fun newToken(): String = ByteArray(32).also { SecureRandom().nextBytes(it) }
        .joinToString("") { "%02x".format(it.toInt() and 0xff) }

    private fun store(context: Context) = AtomicFile(File(context.noBackupFilesDir, FILE_NAME))

    private fun load(context: Context): State = runCatching {
        val bytes = store(context).openRead().use { input ->
            val buffer = ByteArray(2049)
            var count = 0
            while (count < buffer.size) {
                val read = input.read(buffer, count, buffer.size - count)
                if (read < 0) break
                count += read
            }
            require(count <= 2048)
            buffer.copyOf(count)
        }
        val json = JSONObject(bytes.toString(Charsets.UTF_8))
        require(json.getInt("version") == 1)
        val token = json.optString("token").takeIf { Regex("[0-9a-f]{64}").matches(it) }
        State(json.optBoolean("enabled", false) && token != null, token)
    }.getOrElse { State(false, null) }

    private fun save(context: Context, state: State) {
        val file = store(context)
        val output = file.startWrite()
        try {
            val json = JSONObject().put("version", 1).put("enabled", state.enabled)
            state.token?.let { json.put("token", it) }
            output.write(json.toString().toByteArray(Charsets.UTF_8))
            file.finishWrite(output)
        } catch (failure: Throwable) {
            file.failWrite(output)
            throw failure
        }
    }
}
