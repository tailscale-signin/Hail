package com.aistra.hail.utils

import android.content.pm.PackageManager
import android.os.Build
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.Until
import com.aistra.hail.ui.main.MainActivity
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import rikka.shizuku.Shizuku
import java.util.regex.Pattern

/** Same candidate bytes on the minimum OS and current privileged-API OS; no target-app mutations. */
@RunWith(AndroidJUnit4::class)
class PlatformCompatibilityTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val device = UiDevice.getInstance(instrumentation)

    @Test fun mainActivityStartsAndOwnMetadataRemainsReadable() {
        ActivityScenario.launch(MainActivity::class.java).use {
            assertTrue(device.wait(Until.hasObject(By.pkg(context.packageName)), 10_000))
            val own = context.packageManager.getApplicationInfo(context.packageName, 0)
            assertEquals(android.os.Process.myUid(), own.uid)
            assertNotNull(context.packageManager.getLaunchIntentForPackage(context.packageName))
            @Suppress("DEPRECATION")
            val version = context.packageManager.getPackageInfo(context.packageName, 0).versionName
            assertEquals(version, com.aistra.hail.firewall.utils.UpdateChecker.installedVersion(context))
        }
    }

    @Test fun installedComponentsPreservePermissionBoundary() {
        @Suppress("DEPRECATION")
        val info = context.packageManager.getPackageInfo(context.packageName,
            PackageManager.GET_PERMISSIONS or PackageManager.GET_ACTIVITIES or PackageManager.GET_SERVICES)
        val permissions = info.requestedPermissions.orEmpty().toSet()
        assertFalse("No other-app permission mutation grant", "android.permission.GRANT_RUNTIME_PERMISSIONS" in permissions)
        assertFalse("No other-app app-op mutation grant", "android.permission.MANAGE_APP_OPS_MODES" in permissions)
        assertTrue(info.services.orEmpty().none { it.permission == "android.permission.BIND_VPN_SERVICE" })
        val importer = info.activities.orEmpty().single { it.name.endsWith("TrackerCatalogImportActivity") }
        assertFalse("Catalog import is reached through Hail settings", importer.exported)
    }

    @Test fun android17AuthorizedInventoryUsesActualRuntimeReturnType() = runBlocking {
        assertTrue("This test belongs to the API 37 lane", Build.VERSION.SDK_INT >= 37)
        ActivityScenario.launch(MainActivity::class.java).use {
            withTimeout(15_000) { while (!Shizuku.pingBinder()) delay(100) }
            if (Shizuku.checkSelfPermission() != PackageManager.PERMISSION_GRANTED) {
                instrumentation.runOnMainSync { Shizuku.requestPermission(9167) }
                requireNotNull(device.wait(Until.findObject(By.pkg("moe.shizuku.privileged.api")
                    .text(Pattern.compile("Allow all the time", Pattern.CASE_INSENSITIVE))), 12_000)).click()
            }
            withTimeout(15_000) {
                while (Shizuku.checkSelfPermission() != PackageManager.PERMISSION_GRANTED) delay(100)
            }
            assertEquals("The test uses shell authority", 2000, Shizuku.getUid())
            val apps = HShizuku.packageService().applications()
            assertTrue("Inventory includes Hail", apps.any { app -> app.packageName == context.packageName })
            assertTrue("Inventory remains scoped to this Android user", apps.all { app -> app.uid / 100000 == HPackages.myUserId })
        }
    }
}
