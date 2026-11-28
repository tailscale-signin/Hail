package com.aistra.hail.utils

import android.content.Context
import android.content.Intent
import android.content.pm.LauncherApps
import android.content.pm.PackageManager
import android.content.pm.ShortcutInfo
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.Rect
import android.graphics.drawable.BitmapDrawable
import android.net.Uri
import android.os.SystemClock
import androidx.core.graphics.drawable.IconCompat
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.StaleObjectException
import androidx.test.uiautomator.UiDevice
import org.json.JSONObject
import org.junit.Assert.*
import java.io.File
import kotlin.math.abs

/** Verify the bytes and Android grants behind the icon actually stored for a native pin. */
internal object ShortcutIconAssertions {
    fun compatibilityEvidenceDirectory(context: Context) = File(context.filesDir, "verification-shortcut-icons").apply {
        check(isDirectory || mkdirs()) { "Cannot create shortcut compatibility evidence directory" }
    }

    /** Observe the real Home image on both SDKs, including launchers that cache a pending preview. */
    fun verifyNativeTwoColorIcon(context: Context, device: UiDevice, launcher: String, label: String): JSONObject {
        data class Cell(val windowId: Int, val bounds: Rect)
        val automation = InstrumentationRegistry.getInstrumentation().uiAutomation
        val selector = By.pkg(launcher).text(label).enabled(true).clickable(true).longClickable(true)
        fun readCell(): Cell? = try {
            val root = automation.rootInActiveWindow
            if (root?.packageName?.toString() != launcher) null else {
                val node = device.findObject(selector)
                val bounds = node?.visibleBounds
                if (bounds == null || bounds.isEmpty || automation.rootInActiveWindow?.windowId != root.windowId) null
                else Cell(root.windowId, Rect(bounds))
            }
        } catch (_: StaleObjectException) { null }

        val settleDeadline = SystemClock.elapsedRealtime() + 5_000
        var cell: Cell? = null
        var stableSince = 0L
        while (true) {
            val now = SystemClock.elapsedRealtime()
            val fresh = readCell()
            if (fresh == null || fresh != cell) {
                cell = fresh
                stableSince = now
            } else if (now - stableSince >= 500) {
                device.waitForIdle(1_000)
                if (readCell() == cell) break
                cell = null
                stableSince = SystemClock.elapsedRealtime()
            }
            assertTrue("The native shortcut cell must settle before inspecting its pixels", now < settleDeadline)
            SystemClock.sleep(100)
        }
        val settled = requireNotNull(cell)
        val folder = compatibilityEvidenceDirectory(context)
        val started = SystemClock.elapsedRealtime()
        var attempt = 0
        while (true) {
            assertEquals("The same real shortcut cell must remain visible", settled, readCell())
            val workspace = File(folder, "shortcut-icon-native-workspace.png")
            assertTrue("The real launcher must provide a screenshot", device.takeScreenshot(workspace))
            val screen = requireNotNull(BitmapFactory.decodeFile(workspace.path))
            var crop: Bitmap? = null
            val evidence = try {
                assertEquals(device.displayWidth, screen.width)
                assertEquals(device.displayHeight, screen.height)
                val bounds = settled.bounds
                val area = Rect(bounds.left + bounds.width() / 10, bounds.top,
                    bounds.right - bounds.width() / 10, bounds.top + bounds.height() * 7 / 10)
                assertTrue(area.intersect(0, 0, screen.width, screen.height))
                assertFalse(area.isEmpty)
                val image = Bitmap.createBitmap(screen, area.left, area.top, area.width(), area.height())
                crop = image
                val cropFile = File(folder, "shortcut-icon-native.png")
                cropFile.outputStream().use { assertTrue(image.compress(Bitmap.CompressFormat.PNG, 100, it)) }
                val pixels = IntArray(image.width * image.height)
                image.getPixels(pixels, 0, image.width, 0, 0, image.width, image.height)
                val hsv = FloatArray(3)
                var magenta = 0
                var lime = 0
                var leftMagenta = 0
                var rightLime = 0
                fun matches(hue: Float): Boolean {
                    val distance = abs(hsv[0] - hue)
                    return minOf(distance, 360f - distance) <= 18f
                }
                pixels.forEachIndexed { index, pixel ->
                    Color.colorToHSV(pixel, hsv)
                    if (hsv[1] >= 0.65f && hsv[2] >= 0.55f) {
                        if (matches(300f)) { magenta++; if (index % image.width < image.width / 2) leftMagenta++ }
                        if (matches(90f)) { lime++; if (index % image.width >= image.width / 2) rightLime++ }
                    }
                }
                JSONObject().put("cropFile", cropFile.name).put("cropBounds", area.flattenToString())
                    .put("width", image.width).put("height", image.height).put("windowId", settled.windowId)
                    .put("captureAttempt", ++attempt).put("loadWaitMs", SystemClock.elapsedRealtime() - started)
                    .put("firstColor", "#FF00FF").put("secondColor", "#80FF00")
                    .put("firstColorPixels", magenta).put("secondColorPixels", lime)
                    .put("leftFirstColorPixels", leftMagenta).put("rightSecondColorPixels", rightLime)
                    .put("minimumColorPixels", maxOf(24, pixels.size / 50))
            } finally {
                crop?.takeIf { it !== screen }?.recycle()
                screen.recycle()
            }
            File(folder, "shortcut-icon-native-pixels.json").writeText(evidence.toString(2))
            assertEquals("The screenshot must still correspond to the same native icon", settled, readCell())
            val minimum = evidence.getInt("minimumColorPixels")
            if (listOf("firstColorPixels", "secondColorPixels", "leftFirstColorPixels", "rightSecondColorPixels")
                    .all { evidence.getInt(it) >= minimum }) return evidence.put("verified", true)
            val remaining = started + 5_000 - SystemClock.elapsedRealtime()
            assertTrue("The native icon must render both colored halves, not a generic placeholder: $evidence", remaining > 0)
            // Allow bounded asynchronous image loading, without repeating any input or pin request.
            SystemClock.sleep(minOf(200L, remaining))
        }
    }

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
