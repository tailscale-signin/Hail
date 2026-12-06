package com.aistra.hail.privacy

import android.accessibilityservice.AccessibilityServiceInfo
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ApplicationInfo
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.os.Build
import android.os.SystemClock
import android.os.UserManager
import android.view.accessibility.AccessibilityManager
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.Closeable

/**
 * Read-only, current-profile audit. It never reads usage events, running tasks, notifications,
 * or other profiles' packages; it never writes a permission, app-op, or secure setting.
 *
 * Create one instance per Privacy tab. Observe only while the tab is started, then close it
 * when the fragment is destroyed. Scans are cancellable and share one bounded memory cache.
 */
class PrivacyAuditRepository(context: Context) : Closeable {
    private val context = context.applicationContext
    private val cache = PrivacySnapshotCache<PrivacyAuditSnapshot>(
        clock = SystemClock::elapsedRealtime,
        cacheable = { it.inventoryState != PrivacyReadState.UNAVAILABLE }
    )
    private var observing = false
    private var onPackageChanged: (() -> Unit)? = null
    private val packageReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            invalidate()
            onPackageChanged?.invoke()
        }
    }

    fun invalidate() = cache.invalidate()

    /** No persistent receiver, polling, worker, or additional service is installed. */
    @Synchronized
    fun startObservingPackages(onChanged: () -> Unit = {}) {
        onPackageChanged = onChanged
        if (observing) return
        // Package or special-access settings may have changed while the tab was stopped.
        invalidate()
        try {
            ContextCompat.registerReceiver(context, packageReceiver, IntentFilter().apply {
                addAction(Intent.ACTION_PACKAGE_ADDED)
                addAction(Intent.ACTION_PACKAGE_REMOVED)
                addAction(Intent.ACTION_PACKAGE_REPLACED)
                addAction(Intent.ACTION_PACKAGE_CHANGED)
                addDataScheme("package")
            }, ContextCompat.RECEIVER_NOT_EXPORTED)
            observing = true
        } catch (_: RuntimeException) {
            // Re-entry/explicit refresh still revalidates when an OEM refuses observation.
            observing = false
        }
    }

    @Synchronized
    fun stopObservingPackages() {
        onPackageChanged = null
        if (!observing) return
        observing = false
        try {
            context.unregisterReceiver(packageReceiver)
        } catch (_: IllegalArgumentException) {
            // Already unregistered by a destroyed owner.
        }
    }

    override fun close() {
        stopObservingPackages()
        cache.clear()
    }

    suspend fun snapshot(forceRefresh: Boolean = false): PrivacyAuditSnapshot =
        cache.load(forceRefresh) { withContext(Dispatchers.IO) { readSnapshot() } }

    private suspend fun readSnapshot(): PrivacyAuditSnapshot {
        val issues = linkedSetOf<PrivacyAuditIssue>()
        val packageManager = context.packageManager
        val accessibilityPackages = readOrNull {
            val manager = context.getSystemService(Context.ACCESSIBILITY_SERVICE) as? AccessibilityManager
                ?: return@readOrNull null
            manager.getEnabledAccessibilityServiceList(AccessibilityServiceInfo.FEEDBACK_ALL_MASK)
                .map { it.resolveInfo?.serviceInfo?.packageName ?: return@readOrNull null }.toSet()
        }
        if (accessibilityPackages == null) issues.add(PrivacyAuditIssue.ACCESSIBILITY_UNAVAILABLE)
        val notificationPackages = readOrNull {
            NotificationManagerCompat.getEnabledListenerPackages(context).toSet()
        }
        if (notificationPackages == null) issues.add(PrivacyAuditIssue.NOTIFICATION_ACCESS_UNAVAILABLE)
        val profiles = readProfiles()
        if (profiles.state != PrivacyReadState.AVAILABLE) issues.add(PrivacyAuditIssue.PROFILES_UNAVAILABLE)
        currentCoroutineContext().ensureActive()
        val packages = readOrNull { installedPackages(packageManager) }
        if (packages == null) issues.add(PrivacyAuditIssue.PACKAGE_INVENTORY_UNAVAILABLE)
        if (packages != null && packages.size > MAX_AUDIT_PACKAGES) issues.add(PrivacyAuditIssue.INVENTORY_TRUNCATED)
        val apps = ArrayList<PrivacyAppAudit>(minOf(packages?.size ?: 0, MAX_AUDIT_PACKAGES))
        for (info in packages.orEmpty().take(MAX_AUDIT_PACKAGES)) {
            currentCoroutineContext().ensureActive()
            val app = readOrNull { readApp(info, packageManager, accessibilityPackages, notificationPackages) }
            if (app == null) issues.add(PrivacyAuditIssue.PACKAGE_METADATA_PARTIAL) else apps.add(app)
        }
        currentCoroutineContext().ensureActive()
        return PrivacyAuditSnapshot(
            apps = apps.sortedWith(compareBy<PrivacyAppAudit, String>(String.CASE_INSENSITIVE_ORDER) { it.label }
                .thenBy { it.packageName }),
            inventoryState = when {
                packages == null -> PrivacyReadState.UNAVAILABLE
                PrivacyAuditIssue.PACKAGE_METADATA_PARTIAL in issues ||
                    PrivacyAuditIssue.INVENTORY_TRUNCATED in issues -> PrivacyReadState.PARTIAL
                else -> PrivacyReadState.AVAILABLE
            },
            accessibilityState = if (accessibilityPackages == null) PrivacyReadState.UNAVAILABLE else PrivacyReadState.AVAILABLE,
            notificationState = if (notificationPackages == null) PrivacyReadState.UNAVAILABLE else PrivacyReadState.AVAILABLE,
            profiles = profiles,
            issues = issues,
            // Count of packages visible to this ordinary, current-profile PackageManager read.
            installedPackageCount = packages?.size,
            scannedAtElapsedRealtime = SystemClock.elapsedRealtime()
        )
    }

    private fun readApp(
        info: PackageInfo,
        packageManager: PackageManager,
        accessibilityPackages: Set<String>?,
        notificationPackages: Set<String>?
    ): PrivacyAppAudit? {
        val appInfo = info.applicationInfo ?: return null
        val permissions = info.requestedPermissions.orEmpty().toSet()
        val servicePermissions = info.services.orEmpty().mapNotNull { it.permission }.toSet()
        val accessibilityEnabled = accessibilityPackages?.contains(info.packageName)
        val notificationsEnabled = notificationPackages?.contains(info.packageName)
        val capabilities = PrivacyAuditClassifier.capabilities(permissions, servicePermissions).toMutableSet()
        // An enabled service is also evidence even if a package's declared metadata is incomplete.
        if (accessibilityEnabled == true) capabilities.add(PrivacyCapability.ACCESSIBILITY_SERVICE)
        if (notificationsEnabled == true) capabilities.add(PrivacyCapability.NOTIFICATION_LISTENER)
        val label = readOrNull { appInfo.loadLabel(packageManager).toString().trim().take(MAX_LABEL_LENGTH) }
            ?.takeIf { it.isNotEmpty() } ?: info.packageName
        return PrivacyAppAudit(
            packageName = info.packageName,
            label = label,
            uid = appInfo.uid,
            isSystem = appInfo.flags and (ApplicationInfo.FLAG_SYSTEM or ApplicationInfo.FLAG_UPDATED_SYSTEM_APP) != 0,
            isHail = info.packageName == context.packageName,
            enabled = appInfo.enabled,
            stopped = appInfo.flags and ApplicationInfo.FLAG_STOPPED != 0,
            suspended = Build.VERSION.SDK_INT >= Build.VERSION_CODES.N &&
                appInfo.flags and ApplicationInfo.FLAG_SUSPENDED != 0,
            capabilities = capabilities.toSet(),
            usageAccess = PrivacyAuditClassifier.usageAccess(PrivacyCapability.USAGE_ACCESS in capabilities),
            accessibilityAccess = PrivacyAuditClassifier.serviceAccess(
                PrivacyCapability.ACCESSIBILITY_SERVICE in capabilities, accessibilityEnabled),
            notificationAccess = PrivacyAuditClassifier.serviceAccess(
                PrivacyCapability.NOTIFICATION_LISTENER in capabilities, notificationsEnabled)
        )
    }

    private fun readProfiles(): PrivacyProfileAudit {
        val manager = readOrNull { context.getSystemService(Context.USER_SERVICE) as? UserManager }
        val count = readOrNull { manager?.userProfiles?.size }
        val managed = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            readOrNull { manager?.isManagedProfile }
        } else null
        return PrivacyProfileAudit(
            accessibleProfileCount = count,
            currentProfileIsManaged = managed,
            privateSpacePlatformAvailable = Build.VERSION.SDK_INT >= 35,
            state = when {
                count == null -> PrivacyReadState.UNAVAILABLE
                Build.VERSION.SDK_INT >= Build.VERSION_CODES.N && managed == null -> PrivacyReadState.PARTIAL
                else -> PrivacyReadState.AVAILABLE
            }
        )
    }

    private fun installedPackages(packageManager: PackageManager): List<PackageInfo> {
        val flags = PackageManager.GET_PERMISSIONS or PackageManager.GET_SERVICES or
            PackageManager.MATCH_DISABLED_COMPONENTS
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            packageManager.getInstalledPackages(PackageManager.PackageInfoFlags.of(flags.toLong()))
        } else {
            @Suppress("DEPRECATION")
            packageManager.getInstalledPackages(flags)
        }
    }

    private inline fun <T> readOrNull(block: () -> T?): T? = try {
        block()
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: RuntimeException) {
        null
    }

    private companion object {
        // This is a memory defence for a broken/vendor package source, not a normal-device page size.
        const val MAX_AUDIT_PACKAGES = 8192
        const val MAX_LABEL_LENGTH = 256
    }
}
