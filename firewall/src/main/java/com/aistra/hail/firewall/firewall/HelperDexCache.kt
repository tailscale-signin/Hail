package com.aistra.hail.firewall.firewall

import java.io.File
import java.io.FileOutputStream
import java.security.MessageDigest
import java.nio.file.Files
import java.nio.file.attribute.BasicFileAttributes

/** Root helper assets are keyed by bytes, not by a manually maintained versionCode. */
internal object HelperDexCache {
    private data class Verified(val source: String, val file: File, val stamp: String)
    private val verified = mutableMapOf<String, Verified>()

    /** The APK generation and immutable file metadata are cheap to check on a warm command. */
    @Synchronized
    fun resolve(directory: File, sourceIdentity: String, readAsset: () -> ByteArray): File {
        val key = directory.canonicalPath
        verified[key]?.takeIf { it.source == sourceIdentity && stamp(it.file) == it.stamp }?.let { return it.file }
        verified.remove(key)
        val file = install(directory, readAsset())
        val fingerprint = checkNotNull(stamp(file)) { "Verified helper disappeared" }
        verified[key] = Verified(sourceIdentity, file, fingerprint)
        return file
    }

    @Synchronized
    fun invalidate(directory: File) { verified.remove(directory.canonicalPath) }

    private fun stamp(file: File): String? = runCatching {
        if (!file.isFile) return null
        val attributes = Files.readAttributes(file.toPath(), BasicFileAttributes::class.java)
        // File identity detects replacement even when length and timestamp are preserved.
        "${attributes.fileKey()}:${attributes.size()}:${attributes.lastModifiedTime()}:${file.canWrite()}"
    }.getOrNull()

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
