package com.aistra.hail.privacy

/** Hail-owned presentation and launch decisions; no changes to another app's authority. */
internal object HailPrivacyPolicy {
    fun mayLaunch(requireUnlockedDevice: Boolean, deviceLocked: Boolean?): Boolean =
        !requireUnlockedDevice || deviceLocked == false

    /** Action/shortcut tasks have their own permanent exclusion and must never be exposed. */
    fun managesRecentsTask(ownerPackage: String?, rootActivity: String?, hailPackage: String): Boolean =
        ownerPackage == hailPackage && rootActivity in setOf(
            "com.aistra.hail.ui.main.MainActivity",
            "com.aistra.hail.firewall.ui.MainActivity"
        )
}
