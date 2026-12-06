package com.aistra.hail.utils

import android.content.ContentValues
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ShortcutManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.net.Uri
import android.os.Build
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import androidx.core.content.pm.ShortcutInfoCompat
import androidx.core.graphics.drawable.IconCompat
import androidx.preference.PreferenceManager
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.SdkSuppress
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.Until
import com.aistra.hail.app.AppInfo
import com.aistra.hail.R
import com.aistra.hail.app.HailApi
import com.aistra.hail.app.HailData
import com.aistra.hail.shortcut.ShortcutIconStore
import com.aistra.hail.ui.api.InternalActionActivity
import com.aistra.hail.ui.main.MainActivity
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.io.FileNotFoundException
import java.util.regex.Pattern

@RunWith(AndroidJUnit4::class)
@SdkSuppress(minSdkVersion = 29)
class ShortcutIconProviderTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val resolver = context.contentResolver
    private val device = UiDevice.getInstance(instrumentation)
    private val authority get() = "${context.packageName}.shortcut-icons"

    /** Standalone compatibility smoke test: candidate APKs and Launcher3 are sufficient. */
    @Test fun pinsAndLoadsIconsAcrossAndroid29And30() {
        assumeTrue("Pin fixtures require an explicitly opted-in disposable emulator",
            InstrumentationRegistry.getArguments().getString("hailCiFixtures") == "true" &&
                (device.executeShellCommand("getprop ro.kernel.qemu").trim() == "1" ||
                    device.executeShellCommand("getprop ro.boot.qemu").trim() == "1"))
        val manager = requireNotNull(context.getSystemService(ShortcutManager::class.java))
        val launcher = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)
            .resolveActivity(context.packageManager)!!.packageName
        val id = "icon-compat-${SystemClock.elapsedRealtime()}"
        val label = "Hail icon compatibility"
        val coloredBitmap = Bitmap.createBitmap(64, 64, Bitmap.Config.ARGB_8888).apply {
            for (y in 0 until height) for (x in 0 until width)
                setPixel(x, y, if (x < width / 2) Color.MAGENTA else Color.rgb(128, 255, 0))
        }
        // Exercise the production SDK boundary with pixels a generic launcher fallback cannot match.
        val icon = ShortcutIconStore.createIcon(context, coloredBitmap)
        val shortcut = ShortcutInfoCompat.Builder(HShortcuts.appPinShortcut(AppInfo("com.android.settings"), id, label))
            .setIcon(icon).build()
        assertEquals(if (Build.VERSION.SDK_INT >= 30) IconCompat.TYPE_URI else IconCompat.TYPE_BITMAP, icon.type)
        val preferences = PreferenceManager.getDefaultSharedPreferences(context)
        val originalBiometric = HailData.biometricLogin
        preferences.edit().putBoolean(HailData.BIOMETRIC_LOGIN, false).commit()
        // Keep the fixture colors stable: first-open icon repair regenerates real app icons.
        val repairMarker = File(context.noBackupFilesDir, if (Build.VERSION.SDK_INT >= 30)
            "shortcut-icons-restored-uri-v2" else "shortcut-icons-restored-v1")
        val previousMarker = repairMarker.takeIf(File::exists)?.readBytes()
        try {
            repairMarker.writeText("icon-compatibility-test\n")
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                // This shares startup maintenance's lock and atomic version/dirty journal.
                // Once complete, a later startup call skips metadata normalization instead
                // of renaming this new fixture to the target application's actual label.
                assertTrue("Initial shortcut metadata maintenance must finish before the fixture pin",
                    HShortcuts.refreshPinnedAppShortcutsIfNeeded())
                scenario.onActivity { assertTrue(HShortcuts.requestPin(shortcut)) }
                // Android 10 also labels the non-clickable dialog title "Add to Home screen".
                // Approval must target the launcher's actual button, never that title.
                val approve = By.pkg(launcher).clazz("android.widget.Button")
                    .enabled(true).clickable(true)
                    .text(Pattern.compile("add( automatically| to home screen)?", Pattern.CASE_INSENSITIVE))
                assertTrue("Launcher approval button missing", device.wait(Until.hasObject(approve), 15_000))
                assertTrue("The approval dialog must show this shortcut's label",
                    device.hasObject(By.pkg(launcher).text(label)))
                device.dumpWindowHierarchy(File(ShortcutIconAssertions.compatibilityEvidenceDirectory(context),
                    "shortcut-icon-before-approval.xml"))
                // Reacquire after the diagnostic snapshot and approve exactly once.
                requireNotNull(device.findObject(approve)) { "Launcher approval button disappeared" }.click()
                waitFor { manager.pinnedShortcuts.any { it.id == id } }
                val pin = manager.pinnedShortcuts.single { it.id == id }
                assertTrue(pin.isPinned && pin.isEnabled)
                assertEquals("Startup maintenance must preserve the new fixture's label", label, pin.shortLabel.toString())
                assertEquals(HailApi.ACTION_LAUNCH, pin.intent?.action)
                assertEquals("com.android.settings", pin.intent?.getStringExtra(HailData.KEY_PACKAGE))
                assertEquals(InternalActionActivity::class.java.name, pin.intent?.component?.className)
                device.pressHome()
                val nativeIcon = By.pkg(launcher).text(label)
                for (page in 0..8) {
                    if (device.wait(Until.hasObject(nativeIcon), 1_000)) break
                    device.swipe(device.displayWidth * 4 / 5, device.displayHeight / 2,
                        device.displayWidth / 5, device.displayHeight / 2, 100)
                    device.waitForIdle(1_000)
                }
                val visible = requireNotNull(device.findObject(nativeIcon)) { "The real pinned icon must be visible on Home" }
                assertTrue(visible.isEnabled && visible.isClickable && visible.isLongClickable)
                val nativePixels = ShortcutIconAssertions.verifyNativeTwoColorIcon(context, device, launcher, label)
                val evidence = if (Build.VERSION.SDK_INT >= 30) {
                    waitForLauncherRead(launcher, ShortcutIconAssertions.requireUri(context, icon))
                    ShortcutIconAssertions.verifyStoredIcon(context, pin, launcher, icon)
                } else {
                    // Android 10's shell does not hold ACCESS_SHORTCUTS. The actual Home pixels
                    // above verify legacy decoding without pretending Hail is the launcher host.
                    JSONObject().put("shortcutId", pin.id).put("iconType", icon.type)
                        .put("storedIconInspection", "not_available_to_android_10_shell")
                }
                evidence.put("androidSdk", Build.VERSION.SDK_INT).put("launcherPackage", launcher)
                    .put("nativeWorkspacePixels", nativePixels)
                File(ShortcutIconAssertions.compatibilityEvidenceDirectory(context), "shortcut-icon-compatibility.json")
                    .writeText(evidence.toString(2))
            }
        } finally {
            preferences.edit().putBoolean(HailData.BIOMETRIC_LOGIN, originalBiometric).commit()
            if (previousMarker == null) repairMarker.delete() else repairMarker.writeBytes(previousMarker)
            coloredBitmap.recycle()
        }
    }

    @Test @SdkSuppress(minSdkVersion = 30)
    fun publishesReadableBoundedIconsAndMissingAppFallback() {
        val icon = requireNotNull(HShortcuts.appPinShortcut(AppInfo("com.android.settings")).icon)
        val uri = ShortcutIconAssertions.requireUri(context, icon)
        assertEquals("image/png", resolver.getType(uri))
        ShortcutIconAssertions.decodePng(context, uri).recycle()
        val missing = "${context.packageName}.missing_shortcut_icon"
        assertNull(HPackages.getApplicationInfoOrNull(missing))
        val fallback = requireNotNull(HShortcuts.appPinShortcut(AppInfo(missing)).icon)
        ShortcutIconAssertions.decodePng(context, ShortcutIconAssertions.requireUri(context, fallback)).recycle()
        val bitmap = fixtureBitmap()
        try {
            val first = ShortcutIconAssertions.requireUri(context, ShortcutIconStore.createIcon(context, bitmap))
            val second = ShortcutIconAssertions.requireUri(context, ShortcutIconStore.createIcon(context, bitmap))
            assertEquals("Identical complete PNGs should reuse their persistent URI", first, second)
            val decoded = ShortcutIconAssertions.decodePng(context, first)
            try { assertTrue(bitmap.sameAs(decoded)) } finally { decoded.recycle() }
        } finally {
            bitmap.recycle()
        }
        // An unusable modern icon must fall back to Hail's own resource, never re-enter
        // Android's asynchronous bitmap saver or expose a foreign package resource.
        val oversized = Bitmap.createBitmap(257, 1, Bitmap.Config.ARGB_8888)
        try {
            val safe = ShortcutIconStore.createIcon(context, oversized)
            assertEquals(IconCompat.TYPE_RESOURCE, safe.type)
            assertEquals(context.packageName, safe.resPackage)
            assertEquals(R.mipmap.ic_launcher, safe.resId)
        } finally {
            oversized.recycle()
        }
    }

    @Test @SdkSuppress(minSdkVersion = 30)
    fun providerRejectsEscapedUrisAndEveryWriteOperation() {
        val bitmap = fixtureBitmap()
        val uri = try { ShortcutIconAssertions.requireUri(context, ShortcutIconStore.createIcon(context, bitmap)) }
            finally { bitmap.recycle() }
        val provider = requireNotNull(context.packageManager.resolveContentProvider(authority, 0))
        assertFalse(provider.exported)
        assertTrue(provider.grantUriPermissions)
        val bytes = requireNotNull(resolver.openInputStream(uri)).use { it.readBytes() }
        for (mode in listOf("w", "wt", "wa", "rw", "rwt")) {
            rejected("write mode $mode") { resolver.openFileDescriptor(uri, mode)?.use { } }
        }
        rejected("insert") { resolver.insert(uri, ContentValues()) }
        rejected("update") { resolver.update(uri, ContentValues(), null, null) }
        rejected("delete") { resolver.delete(uri, null, null) }
        val file = requireNotNull(uri.lastPathSegment)
        val invalid = listOf(
            "content://$authority/",
            "content://$authority/icons/../$file",
            "content://$authority/icons/%2e%2e/$file",
            "content://$authority/icons%2f$file",
            "content://$authority/icons/%2f$file",
            "content://$authority/icons/%${file.first().code.toString(16)}${file.drop(1)}",
            "content://$authority/icons/${file.uppercase()}",
            "content://$authority/icons/${file.drop(1)}",
            "content://$authority/icons/$file/extra",
            "$uri?displayName=private.txt",
            "$uri#extra"
        )
        invalid.forEach { value -> rejected(value) { resolver.openFileDescriptor(Uri.parse(value), "r")?.use { } } }
        assertArrayEquals("Rejected operations must not modify the icon", bytes,
            requireNotNull(resolver.openInputStream(uri)).use { it.readBytes() })
    }

    @Test @SdkSuppress(minSdkVersion = 30)
    fun shellCanReadOnlyTheExplicitlyGrantedIcon() {
        assertEquals("This test must exercise a different real UID", "2000", shell("id -u").toString(Charsets.UTF_8).trim())
        val bitmap = fixtureBitmap()
        val siblingBitmap = fixtureBitmap().apply { setPixel(0, 0, Color.YELLOW) }
        val uri: Uri
        val sibling: Uri
        try {
            uri = ShortcutIconAssertions.requireUri(context, ShortcutIconStore.createIcon(context, bitmap))
            sibling = ShortcutIconAssertions.requireUri(context, ShortcutIconStore.createIcon(context, siblingBitmap))
        } finally {
            bitmap.recycle()
            siblingBitmap.recycle()
        }
        assertNotEquals(uri, sibling)
        val flags = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
        fun revoke() {
            context.revokeUriPermission("com.android.shell", uri, flags)
            context.revokeUriPermission("com.android.shell", sibling, flags)
        }
        // UiAutomation executes argv directly, not through a shell. Canonical icon URIs
        // contain no whitespace or shell operators, and must not acquire literal quotes.
        fun read(target: Uri) = shell("content read --user ${HPackages.myUserId} --uri $target")
        revoke()
        try {
            val denied = read(uri)
            assertNull("Access is denied by default to another UID", BitmapFactory.decodeByteArray(denied, 0, denied.size))
            context.grantUriPermission("com.android.shell", uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
            assertEquals(PackageManager.PERMISSION_GRANTED,
                context.checkUriPermission(uri, -1, 2000, Intent.FLAG_GRANT_READ_URI_PERMISSION))
            val bytes = read(uri)
            val decoded = requireNotNull(BitmapFactory.decodeByteArray(bytes, 0, bytes.size)) { "Explicit shell read grant did not expose the PNG" }
            try { assertTrue(decoded.width in 1..256 && decoded.height in 1..256) } finally { decoded.recycle() }
            val siblingBytes = read(sibling)
            assertNull("An exact grant must not expose sibling icons", BitmapFactory.decodeByteArray(siblingBytes, 0, siblingBytes.size))
            assertEquals(PackageManager.PERMISSION_DENIED,
                context.checkUriPermission(uri, -1, 2000, Intent.FLAG_GRANT_WRITE_URI_PERMISSION))
            assertArrayEquals("Granting access must not modify the PNG", bytes, read(uri))
        } finally {
            revoke()
        }
        val after = read(uri)
        assertNull("Revocation must remove the other UID's access", BitmapFactory.decodeByteArray(after, 0, after.size))
    }

    private fun fixtureBitmap() = Bitmap.createBitmap(32, 24, Bitmap.Config.ARGB_8888).apply {
        eraseColor(Color.rgb(43, 95, 173))
        setPixel(0, 0, Color.RED)
        setPixel(31, 23, Color.WHITE)
    }

    private fun waitForLauncherRead(launcher: String, uri: Uri) {
        val uid = context.packageManager.getApplicationInfo(launcher, 0).uid
        waitFor { context.checkUriPermission(uri, -1, uid, Intent.FLAG_GRANT_READ_URI_PERMISSION) == PackageManager.PERMISSION_GRANTED }
    }

    private fun waitFor(condition: () -> Boolean) {
        val deadline = SystemClock.elapsedRealtime() + 15_000
        while (!condition() && SystemClock.elapsedRealtime() < deadline) SystemClock.sleep(100)
        assertTrue("Timed out waiting for the real launcher", condition())
    }

    private fun rejected(description: String, operation: () -> Unit) {
        try {
            operation()
            fail("Provider accepted $description")
        } catch (_: FileNotFoundException) {
        } catch (_: SecurityException) {
        } catch (_: UnsupportedOperationException) {
        } catch (_: IllegalArgumentException) {
        }
    }

    private fun shell(command: String): ByteArray = ParcelFileDescriptor.AutoCloseInputStream(
        instrumentation.uiAutomation.executeShellCommand(command)).use { it.readBytes() }
}
