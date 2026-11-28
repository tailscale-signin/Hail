package com.aistra.hail.utils

import android.content.ComponentName
import android.content.Intent
import android.content.pm.LauncherApps
import android.content.pm.PackageManager
import android.content.pm.ShortcutInfo
import android.content.pm.ShortcutManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.drawable.BitmapDrawable
import android.os.BaseBundle
import android.os.Bundle
import android.os.Parcel
import android.os.PersistableBundle
import android.os.SystemClock
import android.util.Base64
import androidx.core.content.LocusIdCompat
import androidx.core.content.pm.ShortcutInfoCompat
import androidx.preference.PreferenceManager
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.Until
import com.aistra.hail.app.AppInfo
import com.aistra.hail.app.HailData
import com.aistra.hail.shortcut.ShortcutIconStore
import com.aistra.hail.shortcut.ShortcutPinStaging
import com.aistra.hail.ui.main.MainActivity
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.io.File
import java.security.MessageDigest
import java.util.regex.Pattern

/** Real native records and pixels, shared by ordinary and separate-process staging tests. */
internal class ShortcutPinStagingFixture {
    val instrumentation = InstrumentationRegistry.getInstrumentation()
    val context = instrumentation.targetContext
    val device = UiDevice.getInstance(instrumentation)
    val manager = requireNotNull(context.getSystemService(ShortcutManager::class.java))
    val launcher = requireNotNull(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)
        .resolveActivity(context.packageManager)).packageName
    val journal get() = File(context.noBackupFilesDir, ShortcutPinStaging.JOURNAL_NAME)
    val repairMarker = File(context.noBackupFilesDir, "shortcut-icons-restored-uri-v2")
    val stateFile = File(context.noBackupFilesDir, "shortcut-staging-restart-test-state-v1.json")
    private val preferences = PreferenceManager.getDefaultSharedPreferences(context)
    private val preferenceKeys = listOf(HailData.BIOMETRIC_LOGIN, HailData.RECENT_SHORTCUTS,
        HailData.DYNAMIC_SHORTCUT_ACTION)

    fun requireDisposableDevice() {
        assumeTrue("Staging fixtures require an explicitly opted-in disposable emulator",
            InstrumentationRegistry.getArguments().getString("hailCiFixtures") == "true" &&
                (device.executeShellCommand("getprop ro.kernel.qemu").trim() == "1" ||
                    device.executeShellCommand("getprop ro.boot.qemu").trim() == "1"))
        assertEquals("The native fixture must use the expected Home", "com.android.launcher3", launcher)
    }

    fun captureOriginal(): JSONObject {
        assertNull("A previous test must not leave an active pin transaction",
            ShortcutPinStaging.pendingShortcutId(context))
        return JSONObject().put("dynamic", JSONArray(manager.dynamicShortcuts.map { shortcut ->
            val bitmap = storedBitmap(shortcut)
            try {
                val parcel = Parcel.obtain()
                try {
                    parcel.writeParcelable(shortcut, 0)
                    JSONObject().put("parcel", encode(parcel.marshall())).put("png", encode(png(bitmap)))
                } finally { parcel.recycle() }
            } finally { bitmap.recycle() }
        })).put("preferences", JSONObject().apply {
            preferenceKeys.forEach { key -> put(key, if (preferences.contains(key)) preferences.all[key] else JSONObject.NULL) }
        }).put("repairMarker", if (repairMarker.exists()) encode(repairMarker.readBytes()) else JSONObject.NULL)
    }

    fun isolate() {
        preferences.edit().putBoolean(HailData.BIOMETRIC_LOGIN, false)
            .putBoolean(HailData.RECENT_SHORTCUTS, true)
            .putString(HailData.DYNAMIC_SHORTCUT_ACTION, HailData.ACTION_NONE).commit()
        repairMarker.writeText("shortcut-staging-test\n")
    }

    fun restoreOriginal(original: JSONObject) {
        // Only our disposable fixture may leave a transaction here; never discard a journal.
        if (ShortcutPinStaging.pendingShortcutId(context) != null) {
            assertTrue("Fixture transaction must be recoverable",
                ShortcutPinStaging.reconcile(context, allowUnpinned = true))
        }
        val restored = original.getJSONArray("dynamic").let { records ->
            List(records.length()) { index ->
                val saved = records.getJSONObject(index)
                val parcel = Parcel.obtain()
                val native = try {
                    val bytes = decode(saved.getString("parcel"))
                    parcel.unmarshall(bytes, 0, bytes.size)
                    parcel.setDataPosition(0)
                    @Suppress("DEPRECATION")
                    requireNotNull(parcel.readParcelable<ShortcutInfo>(ShortcutInfo::class.java.classLoader))
                } finally { parcel.recycle() }
                val bytes = decode(saved.getString("png"))
                val bitmap = requireNotNull(BitmapFactory.decodeByteArray(bytes, 0, bytes.size))
                try {
                    ShortcutInfoCompat.Builder(context, native)
                        .setIcon(ShortcutIconStore.createIcon(context, bitmap)).build().toShortcutInfo()
                } finally { bitmap.recycle() }
            }
        }
        manager.removeAllDynamicShortcuts()
        if (restored.isNotEmpty()) assertTrue(manager.setDynamicShortcuts(restored))
        val previous = original.getJSONObject("preferences")
        preferences.edit().apply {
            preferenceKeys.forEach { key ->
                when (val value = previous.opt(key)) {
                    null, JSONObject.NULL -> remove(key)
                    is Boolean -> putBoolean(key, value)
                    is String -> putString(key, value)
                    else -> error("Unexpected fixture preference type")
                }
            }
        }.commit()
        if (original.isNull("repairMarker")) repairMarker.delete()
        else repairMarker.writeBytes(decode(original.getString("repairMarker")))
    }

    fun fillNativeCapacity(scenario: ActivityScenario<MainActivity>): JSONArray {
        val activity = ComponentName(context, MainActivity::class.java)
        val capacity = manager.maxShortcutCountPerActivity - manager.manifestShortcuts.count { it.activity == activity }
        assertTrue("The fixture needs a real dynamic slot", capacity > 0)
        val packages = context.packageManager.getInstalledApplications(PackageManager.MATCH_DISABLED_COMPONENTS)
            .filter { it.enabled && it.packageName != context.packageName && !it.packageName.endsWith(".test") }
            .map { it.packageName }.sorted().distinctBy { it.hashCode() }.take(capacity)
        assertEquals("Enough installed packages are required to fill actual native capacity", capacity, packages.size)
        val records = packages.mapIndexed { rank, pkg ->
            val shortcut = HShortcuts.appPinShortcut(AppInfo(pkg), pkg.hashCode().toString(), "Preserved recent $rank")
            val intent = Intent(shortcut.intent).addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP)
                .putExtra("staging_fixture", "record-$rank")
                .putExtra("staging_counts", intArrayOf(rank, rank + 1))
                .putExtra("staging_longs", longArrayOf(Long.MAX_VALUE - rank, Long.MIN_VALUE + rank))
                .putExtra("staging_labels", arrayOf("first-$rank", "second-$rank"))
            ShortcutInfoCompat.Builder(shortcut).setActivity(activity).setIntent(intent).setRank(rank)
                .setLongLabel("Preserved long label $rank").setDisabledMessage("Preserved disabled message $rank")
                .setCategories(setOf("hail-staging-fixture", "record-$rank"))
                .setLocusId(LocusIdCompat("hail-staging-$rank"))
                .setExtras(PersistableBundle().apply {
                    putString("text", "reserved-$rank")
                    putInt("rank", rank)
                    putLong("exactLong", Long.MAX_VALUE - rank)
                    putBoolean("enabled", true)
                    putStringArray("labels", arrayOf("first", "second"))
                    putIntArray("counts", intArrayOf(rank, rank + 1))
                    putPersistableBundle("nested", PersistableBundle().apply { putString("value", "nested-$rank") })
                }).build().toShortcutInfo()
        }
        scenario.onActivity {
            manager.removeAllDynamicShortcuts()
            assertTrue("The real platform must accept the full-capacity fixture", manager.setDynamicShortcuts(records))
        }
        assertEquals(capacity, manager.dynamicShortcuts.size)
        return snapshot()
    }

    fun snapshot(): JSONArray = JSONArray(manager.dynamicShortcuts.sortedBy { it.id }.map { record ->
        val bitmap = storedBitmap(record)
        try {
            metadata(record).put("iconWidth", bitmap.width).put("iconHeight", bitmap.height)
                .put("iconPixelsSha256", pixelsHash(bitmap))
        } finally { bitmap.recycle() }
    })

    fun assertRestored(before: JSONArray): JSONArray {
        val after = snapshot()
        assertEquals("Every original dynamic record, rank, intent, metadata field and icon pixel must survive",
            before.toString(), after.toString())
        assertNull(ShortcutPinStaging.pendingShortcutId(context))
        assertFalse("Completed recovery must remove its durable journal", journal.exists())
        return after
    }

    fun assertStaged(id: String, before: JSONArray) {
        assertEquals(id, ShortcutPinStaging.pendingShortcutId(context))
        assertTrue("A stage must be durable before launcher approval", journal.isFile)
        val ids = manager.dynamicShortcuts.map { it.id }.toSet()
        assertEquals(before.length(), ids.size)
        assertTrue(ids.contains(id))
        val oldIds = (0 until before.length()).map { before.getJSONObject(it).getString("id") }.toSet()
        assertEquals("Exactly one original slot is reserved", 1, (oldIds - ids).size)
    }

    fun awaitApproval(label: String) {
        val button = approvalSelector()
        assertTrue("Real launcher approval missing", device.wait(Until.hasObject(button), 15_000))
        assertTrue("The launcher must identify the requested fixture", device.hasObject(By.pkg(launcher).text(label)))
    }

    fun approveOnce() = requireNotNull(device.findObject(approvalSelector())).click()

    fun cancelOnce() = requireNotNull(device.findObject(By.pkg(launcher).clazz("android.widget.Button")
        .enabled(true).clickable(true).text(Pattern.compile("cancel", Pattern.CASE_INSENSITIVE)))).click()

    private fun approvalSelector() = By.pkg(launcher).clazz("android.widget.Button").enabled(true).clickable(true)
        .text(Pattern.compile("add( automatically| to home screen)?", Pattern.CASE_INSENSITIVE))

    fun waitFor(description: String, condition: () -> Boolean) {
        val deadline = SystemClock.elapsedRealtime() + 15_000
        while (!condition() && SystemClock.elapsedRealtime() < deadline) SystemClock.sleep(100)
        assertTrue(description, condition())
    }

    fun storedBitmap(record: ShortcutInfo): Bitmap {
        val automation = instrumentation.uiAutomation
        automation.adoptShellPermissionIdentity("android.permission.ACCESS_SHORTCUTS")
        val drawable = try {
            requireNotNull(context.getSystemService(LauncherApps::class.java))
                .getShortcutIconDrawable(record, context.resources.displayMetrics.densityDpi)
        } finally { automation.dropShellPermissionIdentity() }
        requireNotNull(drawable) { "The platform must decode stored icon ${record.id}" }
        if (drawable is BitmapDrawable) return requireNotNull(drawable.bitmap.copy(Bitmap.Config.ARGB_8888, false))
        val width = drawable.intrinsicWidth.coerceIn(1, 256)
        val height = drawable.intrinsicHeight.coerceIn(1, 256)
        return Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888).also {
            drawable.setBounds(0, 0, width, height)
            drawable.draw(Canvas(it))
        }
    }

    fun writeEvidence(name: String, value: JSONObject) {
        val folder = requireNotNull(context.getExternalFilesDir("verification"))
        val target = File(folder, name)
        target.parentFile!!.mkdirs()
        target.writeText(value.toString(2))
    }

    private fun metadata(record: ShortcutInfo) = JSONObject().put("id", record.id)
        .put("activity", record.activity?.flattenToString()).put("rank", record.rank)
        .put("label", record.shortLabel?.toString()).put("longLabel", record.longLabel?.toString())
        .put("disabledMessage", record.disabledMessage?.toString())
        .put("categories", JSONArray(record.categories.orEmpty().sorted())).put("locus", record.locusId?.id)
        .put("intents", JSONArray(record.intents.orEmpty().map { it.toUri(Intent.URI_INTENT_SCHEME) }))
        .put("intentExtras", JSONArray(record.intents.orEmpty().map { it.extras?.let(::bundleValue) ?: JSONObject.NULL }))
        .put("extras", record.extras?.let(::bundleValue))

    @Suppress("DEPRECATION")
    private fun bundleValue(bundle: BaseBundle): JSONObject = JSONObject().apply {
        bundle.keySet().sorted().forEach { key ->
            val value = bundle[key]
            put(key, JSONObject().put("type", value?.javaClass?.name ?: "null").put("value", when (value) {
                null -> JSONObject.NULL
                is Bundle, is PersistableBundle -> bundleValue(value as BaseBundle)
                is Array<*> -> JSONArray(value.toList())
                is IntArray -> JSONArray(value.toList())
                is LongArray -> JSONArray(value.map { it.toString() })
                is DoubleArray -> JSONArray(value.map { it.toString() })
                is BooleanArray -> JSONArray(value.toList())
                is Long, is Double -> value.toString()
                else -> value
            }))
        }
    }

    companion object {
        fun pixelsHash(bitmap: Bitmap): String {
            val pixels = IntArray(bitmap.width * bitmap.height)
            bitmap.getPixels(pixels, 0, bitmap.width, 0, 0, bitmap.width, bitmap.height)
            val bytes = ByteArrayOutputStream()
            DataOutputStream(bytes).use { data ->
                data.writeInt(bitmap.width); data.writeInt(bitmap.height)
                pixels.forEach(data::writeInt)
            }
            return MessageDigest.getInstance("SHA-256").digest(bytes.toByteArray()).joinToString("") { "%02x".format(it) }
        }
        private fun png(bitmap: Bitmap) = ByteArrayOutputStream().use {
            check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)); it.toByteArray()
        }
        private fun encode(bytes: ByteArray) = Base64.encodeToString(bytes, Base64.NO_WRAP)
        private fun decode(value: String) = Base64.decode(value, Base64.NO_WRAP)
    }
}
