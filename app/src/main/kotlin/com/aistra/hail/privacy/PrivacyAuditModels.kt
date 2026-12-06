package com.aistra.hail.privacy

/** Declared capabilities are audit findings, not accusations or proof of a granted privilege. */
enum class PrivacyCapability {
    APP_INVENTORY,
    USAGE_ACCESS,
    ACCESSIBILITY_SERVICE,
    NOTIFICATION_LISTENER,
    CROSS_PROFILE_ACCESS,
    RUNNING_APP_OBSERVATION
}

enum class PrivacyAccessState {
    NOT_DECLARED,
    DECLARED_UNKNOWN,
    ENABLED,
    NOT_ENABLED,
    UNKNOWN
}

enum class PrivacyReadState { AVAILABLE, PARTIAL, UNAVAILABLE }

enum class PrivacyAuditIssue {
    PACKAGE_INVENTORY_UNAVAILABLE,
    PACKAGE_METADATA_PARTIAL,
    INVENTORY_TRUNCATED,
    ACCESSIBILITY_UNAVAILABLE,
    NOTIFICATION_ACCESS_UNAVAILABLE,
    PROFILES_UNAVAILABLE
}

data class PrivacyAppAudit(
    val packageName: String,
    val label: String,
    val uid: Int,
    val isSystem: Boolean,
    val isHail: Boolean,
    val enabled: Boolean,
    val stopped: Boolean,
    val suspended: Boolean,
    val capabilities: Set<PrivacyCapability>,
    val usageAccess: PrivacyAccessState,
    val accessibilityAccess: PrivacyAccessState,
    val notificationAccess: PrivacyAccessState
)

/** Visible profile metadata only; an unlisted/locked profile is never classified as absent. */
data class PrivacyProfileAudit(
    val accessibleProfileCount: Int?,
    val currentProfileIsManaged: Boolean?,
    val privateSpacePlatformAvailable: Boolean,
    val state: PrivacyReadState
)

data class PrivacyAuditSnapshot(
    val apps: List<PrivacyAppAudit>,
    val inventoryState: PrivacyReadState,
    val accessibilityState: PrivacyReadState,
    val notificationState: PrivacyReadState,
    val profiles: PrivacyProfileAudit,
    val issues: Set<PrivacyAuditIssue>,
    val installedPackageCount: Int?,
    val scannedAtElapsedRealtime: Long
) {
    val truncated: Boolean get() = PrivacyAuditIssue.INVENTORY_TRUNCATED in issues
    val appsWithFindings: List<PrivacyAppAudit> get() = apps.filter { it.capabilities.isNotEmpty() }
    fun count(capability: PrivacyCapability): Int = apps.count { capability in it.capabilities }
}

/** Pure classification shared by the Android reader and regression tests. */
internal object PrivacyAuditClassifier {
    const val QUERY_ALL_PACKAGES = "android.permission.QUERY_ALL_PACKAGES"
    const val PACKAGE_USAGE_STATS = "android.permission.PACKAGE_USAGE_STATS"
    const val BIND_ACCESSIBILITY_SERVICE = "android.permission.BIND_ACCESSIBILITY_SERVICE"
    const val BIND_NOTIFICATION_LISTENER_SERVICE = "android.permission.BIND_NOTIFICATION_LISTENER_SERVICE"
    private val crossProfilePermissions = setOf(
        "android.permission.INTERACT_ACROSS_PROFILES",
        "android.permission.INTERACT_ACROSS_USERS",
        "android.permission.INTERACT_ACROSS_USERS_FULL"
    )
    private val taskObservationPermissions = setOf(
        "android.permission.GET_TASKS",
        "android.permission.REAL_GET_TASKS"
    )

    fun capabilities(permissions: Set<String>, servicePermissions: Set<String>): Set<PrivacyCapability> = buildSet {
        if (QUERY_ALL_PACKAGES in permissions) add(PrivacyCapability.APP_INVENTORY)
        if (PACKAGE_USAGE_STATS in permissions) add(PrivacyCapability.USAGE_ACCESS)
        if (BIND_ACCESSIBILITY_SERVICE in servicePermissions) add(PrivacyCapability.ACCESSIBILITY_SERVICE)
        if (BIND_NOTIFICATION_LISTENER_SERVICE in servicePermissions) add(PrivacyCapability.NOTIFICATION_LISTENER)
        if (permissions.any { it in crossProfilePermissions }) add(PrivacyCapability.CROSS_PROFILE_ACCESS)
        if (permissions.any { it in taskObservationPermissions }) add(PrivacyCapability.RUNNING_APP_OBSERVATION)
    }

    fun serviceAccess(declared: Boolean, enabled: Boolean?): PrivacyAccessState = when {
        enabled == true -> PrivacyAccessState.ENABLED
        !declared -> PrivacyAccessState.NOT_DECLARED
        enabled == null -> PrivacyAccessState.UNKNOWN
        else -> PrivacyAccessState.NOT_ENABLED
    }

    // PACKAGE_USAGE_STATS is governed by a special-access app-op. Manifest metadata cannot
    // establish its effective grant, and this reader never requests app-op management authority.
    fun usageAccess(declared: Boolean): PrivacyAccessState = if (declared) {
        PrivacyAccessState.DECLARED_UNKNOWN
    } else PrivacyAccessState.NOT_DECLARED
}
