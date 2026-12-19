package com.aistra.hail.rog.power

import android.content.Context
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import com.aistra.hail.rog.RogPowerControls
import com.aistra.hail.utils.HShizuku
import com.aistra.hail.utils.HPackages
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** ASUS power modes may depend on Mobile Manager even when Hail automation is off. */
internal object AsusPowerProtection {
    const val MOBILE_MANAGER = "com.asus.mobilemanager"
    fun protected(pkg: String, isAsus: Boolean): Boolean = isAsus && pkg == MOBILE_MANAGER

    /**
     * Restore an installed dependency before requesting a native mode. Mobile Manager
     * is optional on devices without the package. Never install it or change its data.
     */
    @Suppress("DEPRECATION")
    suspend fun ensureEnabled(context: Context) = withContext(Dispatchers.IO) {
        val pm = context.packageManager
        fun info(): ApplicationInfo? = try {
            pm.getApplicationInfo(MOBILE_MANAGER, PackageManager.MATCH_DISABLED_COMPONENTS or PackageManager.MATCH_UNINSTALLED_PACKAGES)
                .takeIf { it.flags and ApplicationInfo.FLAG_INSTALLED != 0 }
        } catch (_: PackageManager.NameNotFoundException) { null }
        var current = info() ?: return@withContext
        if (!current.enabled) {
            RogPowerControls.command("/system/bin/pm", "enable", "--user", "0", MOBILE_MANAGER)
            current = info() ?: error("Mobile Manager is unavailable after enabling")
        }
        if (HPackages.isHidden(current)) {
            check(HShizuku.setAppHidden(MOBILE_MANAGER, false)) { "Could not unhide Mobile Manager" }
            current = info() ?: error("Mobile Manager is unavailable after unhiding")
        }
        if (current.flags and ApplicationInfo.FLAG_SUSPENDED != 0) {
            check(HShizuku.setAppSuspended(MOBILE_MANAGER, false)) { "Could not unsuspend Mobile Manager" }
            current = info() ?: error("Mobile Manager is unavailable after unsuspending")
        }
        check(current.enabled && !HPackages.isHidden(current) &&
            current.flags and ApplicationInfo.FLAG_SUSPENDED == 0) { "Mobile Manager is still disabled or frozen" }
    }
}
