package com.aistra.hail.firewall.daemon

import android.content.Context
import java.io.File
import java.security.SecureRandom

/** Package/user isolation allows Hail, its debug build and upstream ShizuWall to coexist. */
class DaemonIdentity(context: Context) {
    private val app = context.applicationContext
    val stem = "hail-firewall-${app.packageName}-${app.applicationInfo.uid / 100_000}"
    val remoteBase = "/data/local/tmp/$stem"
    val port = 20_000 + app.applicationInfo.uid % 30_000
    private val credential = File(app.noBackupFilesDir, "hail-firewall-daemon-token")

    private fun readToken(): String? =
        credential.takeIf(File::isFile)?.readText()?.trim()?.takeIf { it.matches(Regex("[a-f0-9]{64}")) }

    fun existingToken(): String? = synchronized(lock) { readToken() }

    fun token(): String = synchronized(lock) { readToken() ?: newToken() }

    fun rotateToken(): String = synchronized(lock) { newToken() }

    private fun newToken(): String {
        val token = ByteArray(32).also(SecureRandom()::nextBytes).joinToString("") { "%02x".format(it) }
        credential.parentFile?.mkdirs()
        credential.writeText(token)
        credential.setReadable(false, false)
        credential.setWritable(false, false)
        credential.setReadable(true, true)
        credential.setWritable(true, true)
        return token
    }

    companion object {
        private val lock = Any()
        fun quote(value: String): String = "'" + value.replace("'", "'\\''") + "'"
    }
}
