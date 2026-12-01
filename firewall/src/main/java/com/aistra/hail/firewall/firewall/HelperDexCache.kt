package com.aistra.hail.firewall.firewall

import java.io.File
import java.io.FileOutputStream
import java.security.MessageDigest

/** Root helper assets are keyed by bytes, not by a manually maintained versionCode. */
internal object HelperDexCache {
    private fun digest(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

    @Synchronized
    fun install(directory: File, bytes: ByteArray): File {
        require(bytes.isNotEmpty()) { "Bundled root helper is empty" }
        val identity = digest(bytes)
        val destination = File(directory, "daemon-$identity.dex")
        if (destination.isFile && digest(destination.readBytes()) == identity) return destination

        // Never overwrite a loaded legacy helper in place. Stage on the same filesystem,
        // then publish the immutable content-addressed artifact in one rename.
        val staged = File.createTempFile("daemon-", ".pending", directory)
        try {
            FileOutputStream(staged).use { stream ->
                stream.write(bytes)
                stream.fd.sync()
            }
            check(digest(staged.readBytes()) == identity) { "Root helper integrity check failed" }
            check(staged.setReadOnly()) { "Could not make root helper read-only" }
            check(staged.renameTo(destination)) { "Could not publish root helper atomically" }
            return destination
        } finally {
            staged.delete()
        }
    }
}
