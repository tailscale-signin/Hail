package com.aistra.hail.utils

import android.content.Context
import android.content.Intent
import android.content.pm.LauncherApps
import android.content.pm.PackageManager
import android.content.pm.ShortcutInfo
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.drawable.BitmapDrawable
import android.net.Uri
import androidx.core.graphics.drawable.IconCompat
import androidx.test.platform.app.InstrumentationRegistry
import org.json.JSONObject
import org.junit.Assert.*

/** Verify the bytes and Android grants behind the icon actually stored for a native pin. */
internal object ShortcutIconAssertions {
    fun requireUri(context: Context, icon: IconCompat): Uri {
        assertEquals("Modern shortcuts must bypass Android's bitmap-save path", IconCompat.TYPE_URI, icon.type)
        val uri = icon.uri
        assertEquals("content", uri.scheme)
        assertEquals("${context.packageName}.shortcut-icons", uri.authority)
        assertTrue(uri.path.orEmpty().matches(Regex("/icons/[0-9a-f]{64}\\.png")))
        assertNull(uri.query)
        assertNull(uri.fragment)
        return uri
    }

    fun decodePng(context: Context, uri: Uri): Bitmap {
        val bytes = requireNotNull(context.contentResolver.openInputStream(uri)).use { it.readBytes() }
        assertTrue("Shortcut PNG must stay within the provider's byte budget", bytes.size in 1..512 * 1024)
        return requireNotNull(BitmapFactory.decodeByteArray(bytes, 0, bytes.size)) { "Unreadable shortcut PNG: $uri" }
            .also {
                assertTrue(it.width in 1..256)
                assertTrue(it.height in 1..256)
            }
    }

    fun verifyStoredIcon(context: Context, pin: ShortcutInfo, launcherPackage: String,
                         expected: IconCompat): JSONObject {
        val uri = if (expected.type == IconCompat.TYPE_URI) requireUri(context, expected) else null
        val expectedBitmap = if (uri != null) decodePng(context, uri) else {
            assertEquals(IconCompat.TYPE_BITMAP, expected.type)
            requireNotNull(expected.bitmap)
        }
        val evidence = JSONObject().put("shortcutId", pin.id).put("iconType", expected.type)
        try {
            if (uri != null) {
                val launcherUid = context.packageManager.getApplicationInfo(launcherPackage, 0).uid
                val read = context.checkUriPermission(uri, -1, launcherUid, Intent.FLAG_GRANT_READ_URI_PERMISSION)
                val write = context.checkUriPermission(uri, -1, launcherUid, Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
                assertEquals("The actual launcher UID must have the icon read grant", PackageManager.PERMISSION_GRANTED, read)
                assertEquals("The launcher must never receive icon write access", PackageManager.PERMISSION_DENIED, write)
                evidence.put("uri", uri.toString()).put("launcherUid", launcherUid)
                    .put("launcherReadGranted", true).put("launcherWriteGranted", false)
            }
            // This is Android's stored icon API, not IconCompat.loadDrawable on the input builder.
            // The independent launcher-UID checks above prevent same-UID provider access from
            // accidentally substituting for proof that Home can read this URI.
            val automation = InstrumentationRegistry.getInstrumentation().uiAutomation
            automation.adoptShellPermissionIdentity("android.permission.ACCESS_SHORTCUTS")
            val drawable = try {
                requireNotNull(context.getSystemService(LauncherApps::class.java))
                    .getShortcutIconDrawable(pin, context.resources.displayMetrics.densityDpi)
            } finally {
                automation.dropShellPermissionIdentity()
            }
            assertTrue("Android must decode the stored icon for ${pin.id}", drawable is BitmapDrawable)
            val bitmap = (drawable as BitmapDrawable).bitmap
            assertTrue(bitmap.width in 1..256 && bitmap.height in 1..256)
            val pixels = IntArray(bitmap.width * bitmap.height)
            bitmap.getPixels(pixels, 0, bitmap.width, 0, 0, bitmap.width, bitmap.height)
            assertTrue("The stored icon must contain visible pixels", pixels.any { Color.alpha(it) > 0 })
            val exactPixels = expectedBitmap.sameAs(bitmap)
            // Legacy Android may resize a bitmap before persisting it. A URI icon should
            // instead resolve the exact immutable PNG that Hail published.
            if (uri != null) assertTrue("The stored URI icon must contain the published pixels", exactPixels)
            return evidence.put("width", bitmap.width).put("height", bitmap.height)
                .put("storedPixelsMatch", exactPixels).put("readableBoundedIcon", true)
        } finally {
            // Legacy IconCompat bitmaps may be shared with the app icon cache.
            if (uri != null) expectedBitmap.recycle()
        }
    }
}
