package com.aistra.hail.privacy

enum class PrivacySettingsDestination {
    USAGE_ACCESS,
    ACCESSIBILITY,
    NOTIFICATION_ACCESS,
    APP_DETAILS,
    PRIVATE_DNS,
    PRIVATE_SPACE,
    WORK_PROFILE,
    SYSTEM_PRIVACY,
    SECURITY,
    MANAGE_APPS
}

/** Stable, public Settings actions only. Kept independent of Android for compatibility tests. */
internal object PrivacySettingsPolicy {
    const val APP_DETAILS = "android.settings.APPLICATION_DETAILS_SETTINGS"
    private const val SETTINGS = "android.settings.SETTINGS"
    private const val SECURITY = "android.settings.SECURITY_SETTINGS"
    private const val PRIVACY = "android.settings.PRIVACY_SETTINGS"
    private const val MANAGE_APPS = "android.settings.MANAGE_APPLICATIONS_SETTINGS"

    fun actions(destination: PrivacySettingsDestination, sdk: Int, hasPackage: Boolean): List<String> {
        if (destination == PrivacySettingsDestination.PRIVATE_SPACE && sdk < 35) return emptyList()
        if (destination == PrivacySettingsDestination.PRIVATE_DNS && sdk < 28) return emptyList()
        val primary = when (destination) {
            // Usage-access Settings does not promise a package-specific input contract.
            PrivacySettingsDestination.USAGE_ACCESS -> listOf("android.settings.USAGE_ACCESS_SETTINGS")
            PrivacySettingsDestination.ACCESSIBILITY -> listOf("android.settings.ACCESSIBILITY_SETTINGS")
            PrivacySettingsDestination.NOTIFICATION_ACCESS -> listOf("android.settings.ACTION_NOTIFICATION_LISTENER_SETTINGS")
            PrivacySettingsDestination.APP_DETAILS -> if (hasPackage) listOf(APP_DETAILS, MANAGE_APPS) else listOf(MANAGE_APPS)
            // Android owns Private DNS configuration; only the user changes it in Settings.
            PrivacySettingsDestination.PRIVATE_DNS -> listOf("android.settings.WIRELESS_SETTINGS")
            // Ordinary apps cannot manage hidden profiles. The user opens their device's
            // supported profile settings; Hail never requests HOME or ACCESS_HIDDEN_PROFILES.
            PrivacySettingsDestination.PRIVATE_SPACE -> listOf(SECURITY, PRIVACY)
            PrivacySettingsDestination.WORK_PROFILE -> listOf("android.settings.SYNC_SETTINGS")
            PrivacySettingsDestination.SYSTEM_PRIVACY -> listOf(PRIVACY, SECURITY)
            PrivacySettingsDestination.SECURITY -> listOf(SECURITY)
            PrivacySettingsDestination.MANAGE_APPS -> listOf(MANAGE_APPS)
        }
        return (primary + SETTINGS).distinct()
    }
}
