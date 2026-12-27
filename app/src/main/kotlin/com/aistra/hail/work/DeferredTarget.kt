package com.aistra.hail.work

import android.content.pm.ApplicationInfo
import com.aistra.hail.utils.HPackages

/** A name can be reused after uninstall. App updates retain the original installation identity. */
internal data class DeferredTarget(val uid: Int, val installedAt: Long) {
    fun validFor(profile: Int) = uid >= 0 && uid / 100_000 == profile && installedAt > 0L
    fun matches(current: DeferredTarget?, profile: Int) = validFor(profile) && current == this

    companion object {
        fun read(pkg: String): DeferredTarget? {
            val info = HPackages.getUnhiddenPackageInfoOrNull(pkg) ?: return null
            val application = info.applicationInfo ?: return null
            if (application.flags and ApplicationInfo.FLAG_INSTALLED == 0) return null
            return DeferredTarget(application.uid, info.firstInstallTime)
        }
    }
}
