package com.aistra.hail.shortcut

import android.content.ContentValues
import android.database.Cursor
import android.net.Uri
import android.os.ParcelFileDescriptor
import androidx.core.content.FileProvider
import java.io.File
import java.io.FileNotFoundException

/** A non-exported provider: Android grants launchers access to individual published icon URIs. */
class ShortcutIconProvider : FileProvider() {
    override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor {
        if (mode != "r") throw FileNotFoundException("Shortcut icons are read-only")
        iconFile(uri)
        return super.openFile(uri, mode) ?: throw FileNotFoundException("Shortcut icon could not be opened")
    }

    override fun query(uri: Uri, projection: Array<out String>?, selection: String?,
                       selectionArgs: Array<out String>?, sortOrder: String?): Cursor {
        iconFile(uri)
        return super.query(uri, projection, selection, selectionArgs, sortOrder)
    }

    override fun getType(uri: Uri): String {
        iconFile(uri)
        return "image/png"
    }

    override fun insert(uri: Uri, values: ContentValues?): Uri =
        throw UnsupportedOperationException("Shortcut icons are read-only")

    override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?): Int =
        throw UnsupportedOperationException("Shortcut icons are read-only")

    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int =
        throw UnsupportedOperationException("Shortcut icons are read-only")

    private fun iconFile(uri: Uri): File {
        val context = context ?: throw FileNotFoundException("Shortcut icon provider is unavailable")
        if (uri.scheme != "content" || uri.authority != context.packageName + ShortcutIconStore.AUTHORITY_SUFFIX ||
            uri.query != null || uri.fragment != null || !ICON_PATH.matches(uri.encodedPath.orEmpty())) {
            throw FileNotFoundException("Not a canonical shortcut icon URI")
        }
        val root = File(context.filesDir.canonicalFile, ShortcutIconStore.DIRECTORY_NAME)
        val file = File(root, requireNotNull(uri.lastPathSegment))
        if (root.canonicalFile != root || file.canonicalFile != file || !file.isFile ||
            file.length() !in 1L..ShortcutIconStore.MAX_PNG_BYTES.toLong()) {
            throw FileNotFoundException("Shortcut icon file is unavailable")
        }
        return file
    }

    private companion object {
        val ICON_PATH = Regex("/icons/[0-9a-f]{64}\\.png")
    }
}
