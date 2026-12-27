package com.aistra.hail.rog.power

import android.content.Context
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import com.aistra.hail.utils.HPackages
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** ASUS power modes may depend on Mobile Manager even when Hail automation is off. */
internal object AsusPowerProtection {
    const val MOBILE_MANAGER = "com.asus.mobilemanager"
    fun protected(pkg: String, isAsus: Boolean): Boolean = isAsus && pkg == MOBILE_MANAGER

    fun available(enabled: Boolean, hidden: Boolean, suspended: Boolean) = enabled && !hidden && !suspended

    /** Dependency preflight must never undo user or administrator package restrictions. */
    @Suppress("DEPRECATION")
    suspend fun requireAvailable(context: Context) = withContext(Dispatchers.IO) {
        val current = try {
            context.packageManager.getApplicationInfo(MOBILE_MANAGER,
                PackageManager.MATCH_DISABLED_COMPONENTS or PackageManager.MATCH_UNINSTALLED_PACKAGES)
        } catch (_: PackageManager.NameNotFoundException) {
            return@withContext // Optional on firmware without Mobile Manager.
        }
        if (current.flags and ApplicationInfo.FLAG_INSTALLED == 0) return@withContext
        check(available(current.enabled, HPackages.isHidden(current),
            current.flags and ApplicationInfo.FLAG_SUSPENDED != 0)) {
            "Mobile Manager is disabled, hidden or suspended. Review its settings before using ASUS modes."
        }
    }
}
