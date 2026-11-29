package com.aistra.hail.ui.settings

import android.appwidget.AppWidgetManager
import android.content.Intent
import android.content.pm.ShortcutInfo
import android.content.pm.ShortcutManager
import android.content.pm.LauncherApps
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.Rect
import android.graphics.drawable.BitmapDrawable
import android.net.Uri
import android.os.Build
import android.os.SystemClock
import android.view.accessibility.AccessibilityNodeInfo
import androidx.preference.PreferenceManager
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.SdkSuppress
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.BySelector
import androidx.test.uiautomator.Direction
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.Until
import com.aistra.hail.R
import com.aistra.hail.app.AppInfo
import com.aistra.hail.app.HailApi
import com.aistra.hail.app.HailData
import com.aistra.hail.ui.api.InternalActionActivity
import com.aistra.hail.ui.main.MainActivity
import com.aistra.hail.utils.HShortcuts
import com.aistra.hail.utils.HPackages
import com.aistra.hail.shortcut.ShortcutIconStore
import com.aistra.hail.widget.AllAppsWidget
import com.aistra.hail.widget.AllAppsWidgetCatalog
import com.aistra.hail.widget.AllAppsWidgetFactory
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.util.regex.Pattern
import java.io.File
import java.io.FileNotFoundException

/** Preserve existing widget bindings and individual shortcut identities across app updates. */
@RunWith(AndroidJUnit4::class)
@SdkSuppress(minSdkVersion = 26)
class BulkShortcutLauncherTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val device = UiDevice.getInstance(instrumentation)
    private val launcher get() = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)
        .resolveActivity(context.packageManager)!!.packageName
    private val approve get() = By.pkg(launcher).text(Pattern.compile("add( automatically| to home screen)?", Pattern.CASE_INSENSITIVE))

    private fun await(selector: BySelector) = requireNotNull(device.wait(Until.findObject(selector), 15_000)) {
        val labels = device.findObjects(By.text(Pattern.compile(".+")))
            .map { "${it.text} @ ${it.visibleBounds}" }.take(25)
        "Expected $selector in ${device.currentPackageName}. Visible labels: $labels"
    }

    private fun waitFor(condition: () -> Boolean) {
        val end = SystemClock.elapsedRealtime() + 15_000
        while (SystemClock.elapsedRealtime() < end) {
            if (condition()) return
            SystemClock.sleep(100)
        }
        assertTrue(condition())
    }

    private fun openShortcutSettings() {
        await(By.res(context.packageName, "nav_settings")).click()
        await(By.text(context.getString(R.string.working_mode)))
        val target = By.text(context.getString(R.string.home_surfaces_repair))
        val x = device.displayWidth / 2
        for (page in 1..12) {
            if (device.hasObject(target)) break
            device.swipe(x, device.displayHeight * 3 / 4, x, device.displayHeight / 3, 30)
            device.waitForIdle(1_000)
        }
        await(target)
    }

    private fun clickPreference(@androidx.annotation.StringRes title: Int) {
        val label = context.getString(title)
        // The title can be visible at the bottom edge while its persistent result
        // summary is clipped by Hail's navigation. Bring the complete row into view
        // before invoking it so the subsequent feedback assertion observes the UI.
        for (attempt in 1..4) {
            val row = await(By.text(label))
            if (row.visibleBounds.bottom <= device.displayHeight * 3 / 5) break
            device.swipe(device.displayWidth / 2, device.displayHeight * 3 / 4,
                device.displayWidth / 2, device.displayHeight / 2, 20)
            device.waitForIdle(500)
        }
        var geometry: Pair<Int, Rect>? = null
        var stableSince = SystemClock.elapsedRealtime()
        waitFor {
            val current = visiblePreference(label)?.let {
                it.windowId to Rect().also(it::getBoundsInScreen)
            }
            val now = SystemClock.elapsedRealtime()
            if (current == null || current != geometry) {
                geometry = current
                stableSince = now
            }
            current != null && now - stableSince >= 500
        }
        val node = requireNotNull(visiblePreference(label)) { "Visible preference disappeared: $label" }
        assertEquals("Preference moved after settling", geometry,
            node.windowId to Rect().also(node::getBoundsInScreen))
        // Compose does not implement provider text search. A fallback coordinate
        // tap can merely stop the preceding scroll; use the actual visible action.
        val accepted = node.performAction(AccessibilityNodeInfo.ACTION_CLICK)
        val evidence = "label=$label; bounds=${geometry?.second}; window=${node.windowId}; accepted=$accepted\n"
        context.getExternalFilesDir("verification")?.let { folder ->
            folder.mkdirs()
            File(folder, "widget-refresh-button-activation.txt").writeText(evidence)
        }
        assertTrue("Android must accept the visible preference's ACTION_CLICK: $evidence", accepted)
    }

    private fun visiblePreference(label: String): AccessibilityNodeInfo? {
        val root = instrumentation.uiAutomation.rootInActiveWindow ?: return null
        if (root.packageName?.toString() != context.packageName) return null
        // Walk fresh virtual children, as UiAutomator does, instead of calling
        // findAccessibilityNodeInfosByText on Compose's node provider.
        val nodes = mutableListOf(root)
        var index = 0
        var childReads = 0
        while (index < nodes.size) {
            val parent = nodes[index++]
            val count = parent.childCount
            if (childReads + count > 1_024) return null
            childReads += count
            repeat(count) { parent.getChild(it)?.let(nodes::add) }
        }
        var node = nodes.filter {
            it.text?.toString() == label && it.packageName?.toString() == context.packageName &&
                it.windowId == root.windowId && it.isEnabled && it.isVisibleToUser
        }.singleOrNull() ?: return null
        var ancestors = 0
        while (!node.isClickable) {
            if (++ancestors > 32) return null
            node = node.parent ?: return null
        }
        val bounds = Rect().also(node::getBoundsInScreen)
        return node.takeIf {
            it.packageName?.toString() == context.packageName && it.windowId == root.windowId &&
                it.isEnabled && it.isVisibleToUser && !bounds.isEmpty &&
                Rect.intersects(bounds, Rect(0, 0, device.displayWidth, device.displayHeight)) &&
                it.actionList.any { action -> action.id == AccessibilityNodeInfo.ACTION_CLICK }
        }
    }

    @Test fun existingWidgetCanBeRestoredRefreshedAndAddedAgain() {
        val prefs = PreferenceManager.getDefaultSharedPreferences(context)
        val originalMode = HailData.workingMode
        val biometric = HailData.biometricLogin
        prefs.edit().putString(HailData.WORKING_MODE, HailData.MODE_DEFAULT).putBoolean(HailData.BIOMETRIC_LOGIN, false).commit()
        try {
            ActivityScenario.launch(MainActivity::class.java).use {
                openShortcutSettings()
                assertTrue("Fresh CI installation must have no widget", AllAppsWidget.widgetIds(context).isEmpty())
                instrumentation.runOnMainSync { AllAppsWidget.requestPin(context) }
                await(approve)
                device.pressBack()
                await(By.text(context.getString(R.string.home_surfaces_repair)))
                assertTrue(AllAppsWidget.widgetIds(context).isEmpty())
                instrumentation.runOnMainSync { AllAppsWidget.requestPin(context) }
                await(approve).click()
                waitFor { AllAppsWidget.widgetIds(context).size == 1 }

                val ids = AllAppsWidget.widgetIds(context)
                // Rebuild restored host IDs and exercise the new adapter/PendingIntent identity.
                AllAppsWidget().onRestored(context, intArrayOf(987654), ids)
                val manager = AppWidgetManager.getInstance(context)
                ids.forEach { id -> assertTrue(manager.getAppWidgetOptions(id)
                    .getBoolean(AppWidgetManager.OPTION_APPWIDGET_RESTORE_COMPLETED)) }
                device.pressHome()
                val gridSelector = By.res(context.packageName, "all_apps_grid")
                await(gridSelector)
                if (InstrumentationRegistry.getArguments().getString("hailCiFixtures") == "true") {
                    // Exercise real launcher process loss on the disposable CI device, preserving its layout data.
                    device.executeShellCommand("am force-stop $launcher")
                    device.pressHome()
                    assertEquals(ids.toList(), AllAppsWidget.widgetIds(context).toList())
                    // A restarted launcher may open its default page rather than the widget's page.
                    for (page in 1..5) {
                        if (device.wait(Until.hasObject(gridSelector), 2_000)) break
                        device.swipe(device.displayWidth * 3 / 4, device.displayHeight / 2,
                            device.displayWidth / 4, device.displayHeight / 2, 25)
                    }
                    await(gridSelector)
                }
                context.getExternalFilesDir("verification")?.let { folder ->
                    folder.mkdirs()
                    device.takeScreenshot(java.io.File(folder, "all-apps-widget.png"))
                }
                val label = context.packageManager.getApplicationInfo("com.android.settings", 0)
                    .loadLabel(context.packageManager).toString()
                val cell = By.res(context.packageName, "widget_app_label").text(label)
                for (page in 1..15) {
                    if (device.hasObject(cell)) break
                    await(gridSelector).scroll(Direction.DOWN, 0.8f)
                }
                await(cell).click()
                assertTrue("Widget click must reach Android Settings through Hail", device.wait(
                    Until.hasObject(By.pkg("com.android.settings").depth(0)), 15_000))

                context.startActivity(Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                await(By.res(context.packageName, "nav_settings"))
                // MainActivity retains Settings and its scroll state on returning from the launcher.
                if (!device.hasObject(By.text(context.getString(R.string.home_surfaces_repair)))) openShortcutSettings()
                val repair = By.text(context.getString(R.string.home_surfaces_repair))
                for (page in 1..4) {
                    if (device.hasObject(repair)) break
                    device.swipe(device.displayWidth / 2, device.displayHeight * 3 / 4,
                        device.displayWidth / 2, device.displayHeight / 2, 25)
                }
                clickPreference(R.string.home_surfaces_repair)
                await(By.text(context.getString(R.string.home_surfaces_refreshed)))
                assertEquals("Refreshing must not add duplicate widgets or queue more launcher prompts", ids.toList(), AllAppsWidget.widgetIds(context).toList())
                assertFalse(device.hasObject(approve))
                // Existing/orphaned IDs must never prevent an explicit request to the current launcher.
                instrumentation.runOnMainSync { AllAppsWidget.requestPin(context) }
                await(approve)
                device.pressBack()
                assertEquals(ids.toList(), AllAppsWidget.widgetIds(context).toList())
            }
        } finally {
            prefs.edit().putString(HailData.WORKING_MODE, originalMode).putBoolean(HailData.BIOMETRIC_LOGIN, biometric).commit()
        }
    }

    @Test fun catalogContainsDisabledLaunchersAndUsesFixedPrivateLaunchRoute() {
        val entries = AllAppsWidgetCatalog.load(context)
        assertEquals(entries.size, entries.map { it.packageName }.toSet().size)
        assertTrue(entries.any { it.packageName == "com.android.settings" })
        if (InstrumentationRegistry.getArguments().getString("hailCiFixtures") == "true") {
            assertTrue("Manifest-disabled app remains available to Hail's thaw-and-launch route",
                entries.any { it.packageName == "com.aistra.hail.testfixture.dormant" })
        }
        val factory = AllAppsWidgetFactory(context)
        factory.onDataSetChanged()
        assertTrue(factory.hasStableIds())
        assertEquals(entries.size, factory.getCount())
        val before = (0 until factory.getCount()).map(factory::getItemId)
        factory.onDataSetChanged()
        assertEquals(before, (0 until factory.getCount()).map(factory::getItemId))
        assertEquals(factory.getCount(), before.toSet().size)
        val template = AllAppsWidget.launchTemplate(context, 42)
        assertEquals(InternalActionActivity::class.java.name, template.component?.className)
        assertEquals(HailApi.ACTION_LAUNCH, template.action)
        assertTrue(template.filterEquals(AllAppsWidget.launchTemplate(context, 42)))
        assertFalse(template.filterEquals(AllAppsWidget.launchTemplate(context, 43)))
        val hostileFillIn = Intent(HailApi.ACTION_FREEZE).putExtra(HailData.KEY_PACKAGE, "com.android.settings")
            .putExtra(HailData.KEY_TAG, "Unexpected batch")
        template.fillIn(hostileFillIn, 0)
        assertEquals("Collection items cannot substitute a destructive action", HailApi.ACTION_LAUNCH, template.action)
        assertEquals("com.android.settings", HailApi.parse(template).getStringExtra(HailData.KEY_PACKAGE))
        assertNull(HailApi.parse(template).getStringExtra(HailData.KEY_TAG))
        factory.onDestroy()
    }

    @Test fun pinnedAppShortcutKeepsItsIdAndActionAcrossRefresh() {
        val manager = requireNotNull(context.getSystemService(ShortcutManager::class.java))
        val id = "widget-stability-settings"
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            scenario.onActivity {
                assertTrue(HShortcuts.requestPin(HShortcuts.appPinShortcut(AppInfo("com.android.settings"), id = id)))
            }
            await(approve).click()
            waitFor { manager.pinnedShortcuts.any { it.id == id } }
            assertTrue(HShortcuts.refreshPinnedAppShortcuts())
            val pinned = manager.pinnedShortcuts.single { it.id == id }
            assertEquals(HailApi.ACTION_LAUNCH, pinned.intent?.action)
            assertEquals("com.android.settings", pinned.intent?.getStringExtra(HailData.KEY_PACKAGE))
            assertEquals(InternalActionActivity::class.java.name, pinned.intent?.component?.className)
            assertTrue(pinned.isEnabled)
        }
    }

    @Test fun repairsRestoredAppTagAndGlobalIconsWithoutChangingTheirIdentities() {
        assumeTrue("Restore fixtures require an explicitly opted-in disposable emulator",
            InstrumentationRegistry.getArguments().getString("hailCiFixtures") == "true" &&
                (device.executeShellCommand("getprop ro.kernel.qemu").trim() == "1" ||
                    device.executeShellCommand("getprop ro.boot.qemu").trim() == "1"))
        val manager = requireNotNull(context.getSystemService(ShortcutManager::class.java))
        val prefix = "restore-repair-${SystemClock.elapsedRealtime()}"
        val tag = "Preserved shortcut tag"
        val requests = linkedMapOf(
            "$prefix-app" to HailApi.getIntentForPackage(HailApi.ACTION_LAUNCH, "com.android.settings")
                .putExtra(HailData.KEY_TAG, tag),
            "$prefix-tag" to HailApi.getIntentForTag(HailApi.ACTION_FREEZE_TAG, tag),
            "$prefix-global" to Intent(HailApi.ACTION_LOCK)
        )
        val wideBitmap = Bitmap.createBitmap(1024, 512, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.MAGENTA) }
        // This scenario exercises explicit regeneration. Suppress first-open repair while
        // constructing its broken-icon fixture, then restore the original marker exactly.
        val repairMarker = File(context.noBackupFilesDir, if (Build.VERSION.SDK_INT >= 30)
            "shortcut-icons-restored-uri-v2" else "shortcut-icons-restored-v1")
        val previousMarker = repairMarker.takeIf(File::exists)?.readBytes()
        try {
            repairMarker.writeText("manual-repair-test\n")
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                requests.forEach { (id, request) ->
                    scenario.onActivity {
                        HShortcuts.addPinShortcut(BitmapDrawable(context.resources, wideBitmap), id, id, request)
                    }
                    await(approve).click()
                    waitFor { manager.pinnedShortcuts.any { it.id == id } }
                    context.startActivity(Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                    await(By.res(context.packageName, "nav_settings"))
                }
                val beforeIds = manager.pinnedShortcuts.map { it.id }.toSet()
                if (Build.VERSION.SDK_INT >= 30) {
                    // Simulate the icon bytes being absent after restore. Remove only this
                    // test's distinct wide-magenta placeholder, never another pin's app icon.
                    val placeholders = File(context.filesDir, ShortcutIconStore.DIRECTORY_NAME)
                        .listFiles().orEmpty().filter { file ->
                            if (!file.name.matches(Regex("[0-9a-f]{64}\\.png"))) return@filter false
                            val bitmap = BitmapFactory.decodeFile(file.path) ?: return@filter false
                            try {
                                bitmap.width > bitmap.height && bitmap.getPixel(0, 0) == Color.MAGENTA &&
                                    bitmap.getPixel(bitmap.width / 2, bitmap.height / 2) == Color.MAGENTA
                            } finally {
                                bitmap.recycle()
                            }
                        }
                    assertEquals("All three identical placeholders should share one complete PNG", 1, placeholders.size)
                    val placeholder = placeholders.single()
                    val oldUri = Uri.parse("content://${context.packageName}.shortcut-icons/icons/${placeholder.name}")
                    assertTrue(requireNotNull(context.contentResolver.openInputStream(oldUri)).use { it.read() >= 0 })
                    val automation = instrumentation.uiAutomation
                    automation.adoptShellPermissionIdentity("android.permission.ACCESS_SHORTCUTS")
                    try {
                        val apps = requireNotNull(context.getSystemService(LauncherApps::class.java))
                        requests.keys.forEach { id ->
                            val stored = manager.pinnedShortcuts.single { it.id == id }
                            val icon = apps.getShortcutIconDrawable(stored, context.resources.displayMetrics.densityDpi)
                            assertTrue("The native pin must still reference the test placeholder", icon is BitmapDrawable)
                            val pixels = (icon as BitmapDrawable).bitmap
                            assertTrue(pixels.width > pixels.height)
                            assertEquals(Color.MAGENTA, pixels.getPixel(pixels.width / 2, pixels.height / 2))
                        }
                    } finally {
                        automation.dropShellPermissionIdentity()
                    }
                    assertTrue("The restore fixture must actually remove the referenced bytes", placeholder.delete())
                    try {
                        context.contentResolver.openInputStream(oldUri)?.use { }
                        org.junit.Assert.fail("The missing cached icon must not silently read unrelated data")
                    } catch (_: FileNotFoundException) {
                    }
                }
                // System restore can deliver pins before their target APK. Do not report a
                // complete repair or replace that pin's metadata with a generic placeholder.
                val appId = requests.keys.first()
                val original = manager.pinnedShortcuts.single { it.id == appId }
                val missingPackage = "${context.packageName}.restore_missing_${SystemClock.elapsedRealtime()}"
                assertNull(HPackages.getApplicationInfoOrNull(missingPackage))
                val missingIntent = Intent(requireNotNull(original.intent))
                    .putExtra(HailData.KEY_PACKAGE, missingPackage)
                fun replaceAppIntent(intent: Intent) = manager.updateShortcuts(listOf(
                    ShortcutInfo.Builder(context, appId).setShortLabel(original.shortLabel ?: appId)
                        .setIntent(intent).build()
                ))
                assertTrue(replaceAppIntent(missingIntent))
                try {
                    assertFalse("A target APK that has not restored must leave repair retryable",
                        HShortcuts.refreshPinnedAppShortcuts(regenerateIcons = true))
                    val pending = manager.pinnedShortcuts.single { it.id == appId }
                    assertEquals(missingPackage, pending.intent?.getStringExtra(HailData.KEY_PACKAGE))
                    assertEquals(tag, pending.intent?.getStringExtra(HailData.KEY_TAG))
                    assertEquals(original.shortLabel.toString(), pending.shortLabel.toString())
                } finally {
                    assertTrue(replaceAppIntent(requireNotNull(original.intent)))
                }
                assertTrue(HShortcuts.refreshPinnedAppShortcuts(regenerateIcons = true))
                val repaired = manager.pinnedShortcuts.associateBy { it.id }
                assertEquals("Repair must not add or remove native pins", beforeIds, repaired.keys)
                requests.forEach { (id, request) ->
                    val pin = repaired.getValue(id)
                    assertEquals(request.action, pin.intent?.action)
                    assertEquals(request.getStringExtra(HailData.KEY_PACKAGE), pin.intent?.getStringExtra(HailData.KEY_PACKAGE))
                    assertEquals(request.getStringExtra(HailData.KEY_TAG), pin.intent?.getStringExtra(HailData.KEY_TAG))
                    assertEquals(InternalActionActivity::class.java.name, pin.intent?.component?.className)
                    assertTrue(pin.isEnabled)
                }
                // Use Android's actual stored icon, not the input builder. The distinct wide
                // placeholder makes replacement observable for app, tag and global shortcuts.
                val automation = instrumentation.uiAutomation
                automation.adoptShellPermissionIdentity("android.permission.ACCESS_SHORTCUTS")
                try {
                    val apps = requireNotNull(context.getSystemService(LauncherApps::class.java))
                    requests.keys.forEach { id ->
                        val icon = apps.getShortcutIconDrawable(repaired.getValue(id), context.resources.displayMetrics.densityDpi)
                        assertTrue("Android must decode the repaired stored icon for $id", icon is BitmapDrawable)
                        val bitmap = (icon as BitmapDrawable).bitmap
                        assertTrue(bitmap.width in 1..minOf(256, manager.iconMaxWidth))
                        assertTrue(bitmap.height in 1..minOf(256, manager.iconMaxHeight))
                        assertEquals("Repair replaces the wide placeholder with the action's square icon", bitmap.width, bitmap.height)
                    }
                } finally {
                    automation.dropShellPermissionIdentity()
                }
                assertFalse("Metadata repair must not open another approval prompt", device.hasObject(approve))
            }
        } finally {
            if (previousMarker == null) repairMarker.delete() else repairMarker.writeBytes(previousMarker)
            wideBitmap.recycle()
        }
    }
}
