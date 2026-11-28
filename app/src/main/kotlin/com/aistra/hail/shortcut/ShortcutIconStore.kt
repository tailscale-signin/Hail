package com.aistra.hail.shortcut

import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import android.os.Build
import android.util.AtomicFile
import android.util.Log
import androidx.core.content.FileProvider
import androidx.core.graphics.drawable.IconCompat
import com.aistra.hail.R
import kotlinx.coroutines.CancellationException
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.security.MessageDigest

/** Immutable, bounded icon files. No application singleton is needed to serve them. */
internal object ShortcutIconStore {
    const val DIRECTORY_NAME = "shortcut-icons"
    const val AUTHORITY_SUFFIX = ".shortcut-icons"
    const val MAX_PNG_BYTES = 512 * 1024
    private const val MAX_TOTAL_BYTES = 256L * 1024 * 1024
    private const val MAX_ICON_EDGE = 256
    private const val HEX = "0123456789abcdef"

    fun createIcon(context: Context, bitmap: Bitmap): IconCompat {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return IconCompat.createWithBitmap(bitmap)
        return try {
            IconCompat.createWithContentUri(store(context, bitmap))
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            // A bitmap fallback would re-enter the framework's asynchronous bitmap-saving path.
            Log.w("Hail", "Shortcut icon storage unavailable; using Hail's resource icon", error)
            IconCompat.createWithResource(context, R.mipmap.ic_launcher)
        }
    }

    @Synchronized
    private fun store(context: Context, bitmap: Bitmap): Uri {
        if (bitmap.width !in 1..MAX_ICON_EDGE || bitmap.height !in 1..MAX_ICON_EDGE) {
            throw IOException("Shortcut icon exceeds the bounded pixel size")
        }
        val bytes = ByteArrayOutputStream().use { output ->
            if (!bitmap.compress(Bitmap.CompressFormat.PNG, 100, output)) {
                throw IOException("Shortcut icon PNG encoding failed")
            }
            output.toByteArray()
        }
        if (bytes.isEmpty() || bytes.size > MAX_PNG_BYTES) throw IOException("Shortcut icon PNG exceeds its byte budget")
        val digest = MessageDigest.getInstance("SHA-256").digest(bytes)
        val name = buildString(64) {
            for (value in digest) {
                val unsigned = value.toInt() and 0xff
                append(HEX[unsigned ushr 4])
                append(HEX[unsigned and 0xf])
            }
        } + ".png"
        val root = File(context.filesDir.canonicalFile, DIRECTORY_NAME)
        if (!root.isDirectory && !root.mkdirs() && !root.isDirectory) {
            throw IOException("Shortcut icon directory is unavailable")
        }
        if (root.canonicalFile != root) throw IOException("Shortcut icon directory must not be a symbolic link")
        val file = File(root, name)
        if (file.canonicalFile != file) throw IOException("Shortcut icon file must not be a symbolic link")
        if (!matches(file, bytes)) {
            val entries = root.listFiles() ?: throw IOException("Shortcut icon directory cannot be read")
            var total = 0L
            for (entry in entries) {
                if (!entry.isFile || entry.canonicalFile != entry) {
                    throw IOException("Shortcut icon directory contains an unexpected entry")
                }
                total += entry.length()
                if (total > MAX_TOTAL_BYTES) throw IOException("Shortcut icon storage budget is full")
            }
            // Reserve the complete temporary write too. Existing pinned icons are never evicted.
            if (bytes.size.toLong() > MAX_TOTAL_BYTES - total) throw IOException("Shortcut icon storage budget is full")
            val atomic = AtomicFile(file)
            val output = atomic.startWrite()
            try {
                output.write(bytes)
                atomic.finishWrite(output)
            } catch (error: Exception) {
                atomic.failWrite(output)
                throw error
            }
            // AtomicFile can log a failed rename without throwing; never publish an incomplete URI.
            if (!matches(file, bytes)) throw IOException("Shortcut icon write did not complete")
        }
        return FileProvider.getUriForFile(context, context.packageName + AUTHORITY_SUFFIX, file)
    }

    private fun matches(file: File, bytes: ByteArray): Boolean =
        file.isFile && file.length() == bytes.size.toLong() && file.readBytes().contentEquals(bytes)
}
