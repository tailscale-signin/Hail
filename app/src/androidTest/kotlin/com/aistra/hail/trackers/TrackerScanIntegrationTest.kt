package com.aistra.hail.trackers

import android.Manifest
import android.content.pm.PackageManager
import android.os.Process
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.UiDevice
import com.aistra.hail.firewall.trackers.TrackerCategory
import com.aistra.hail.firewall.trackers.TrackerPreferences
import com.aistra.hail.firewall.trackers.TrackerRepository
import com.aistra.hail.firewall.trackers.TrackerScanner
import com.aistra.hail.firewall.trackers.categoriesOf
import com.aistra.hail.firewall.utils.AppKey
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class TrackerScanIntegrationTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val device = UiDevice.getInstance(instrumentation)
    private val packageName = "com.aistra.hail.testfixture.trackers"
    private val userId = Process.myUid() / 100_000

    @Test fun installedDexAndManifestInspectionRemainReadOnlyAndShared() = runBlocking {
        val automatic = TrackerPreferences.automaticScanning(context)
        TrackerPreferences.setAutomaticScanning(context, false)
        try {
            install(1)
            TrackerRepository.forget(context, packageName, userId)
            val before = context.packageManager.checkPermission(Manifest.permission.CAMERA, packageName)
            val result = TrackerRepository.scan(context, packageName, userId) as TrackerScanner.ScanResult.Success
            assertTrue("Every APK and DEX was inspected", result.complete)
            assertTrue(result.trackers.any { it.id == 49 && TrackerCategory.ANALYTICS in categoriesOf(it) })
            assertEquals(result.trackers.map { it.id }.distinct().size, result.trackers.size)
            val inspection = requireNotNull(result.inspection)
            assertTrue(inspection.components.any { it.name.endsWith(".BootReceiver") && it.bootReceiver && it.exported })
            assertTrue(inspection.components.any { it.name.endsWith(".DeclaredService") && it.type == "service" && !it.exported })
            assertTrue(inspection.permissions.any { it.name == Manifest.permission.CAMERA && it.granted == false })
            assertEquals(PackageManager.PERMISSION_DENIED, before)
            assertEquals(before, context.packageManager.checkPermission(Manifest.permission.CAMERA, packageName))
            assertEquals(result, TrackerRepository.results.value[AppKey.of(userId, packageName)])
            val cached = TrackerRepository.scan(context, packageName, userId) as TrackerScanner.ScanResult.Success
            assertEquals("Unchanged installed APK reuses its scan", result.scannedAt, cached.scannedAt)
            assertTrue(cached.addedIds.isEmpty() && cached.removedIds.isEmpty())
        } finally {
            TrackerPreferences.setAutomaticScanning(context, automatic)
        }
    }

    @Test fun packageUpdateKeepsCompleteHistoryAndProfilesDoNotBorrowResults() = runBlocking {
        val automatic = TrackerPreferences.automaticScanning(context)
        TrackerPreferences.setAutomaticScanning(context, false)
        try {
            install(1)
            TrackerRepository.forget(context, packageName, userId)
            val first = TrackerRepository.scan(context, packageName, userId) as TrackerScanner.ScanResult.Success
            assertTrue(first.complete)
            install(2)
            TrackerRepository.invalidate(context, packageName, userId)
            val second = TrackerRepository.scan(context, packageName, userId) as TrackerScanner.ScanResult.Success
            assertTrue(second.complete)
            assertEquals(2L, second.versionCode)
            assertTrue("AdMob was added", 312 in second.addedIds)
            assertTrue("Firebase Analytics was removed", 49 in second.removedIds)
            assertFalse(second.trackers.any { it.id == 49 })
            val unavailable = TrackerRepository.scan(context, packageName, 999)
            assertTrue("An inaccessible profile cannot reuse owner results", unavailable is TrackerScanner.ScanResult.Failed)
            assertEquals(second, TrackerRepository.results.value[AppKey.of(userId, packageName)])
        } finally {
            install(1)
            TrackerRepository.forget(context, packageName, userId)
            TrackerPreferences.setAutomaticScanning(context, automatic)
        }
    }

    private fun install(version: Int) {
        val output = device.executeShellCommand("pm install -r -d /data/local/tmp/hail-trackers-v$version.apk")
        assertTrue("Fixture install: $output", output.contains("Success"))
        // Package installation returns before the system's ADDED/REPLACED
        // broadcasts necessarily reach Hail. Those receivers deliberately
        // invalidate tracker results, including when automatic scans are off.
        // Wait for delivery before beginning the explicit scan, so a delayed
        // replacement event cannot erase the cache during the isolation assertion.
        val broadcasts = device.executeShellCommand("timeout 60s am wait-for-broadcast-idle")
        assertTrue("Fixture package broadcasts must finish: $broadcasts",
            broadcasts.contains("All broadcast queues are idle!"))
        instrumentation.waitForIdleSync()
    }
}
