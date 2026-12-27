package com.aistra.hail.app

import android.content.Intent
import android.content.pm.ApplicationInfo
import android.os.Build
import androidx.preference.PreferenceManager
import com.aistra.hail.BuildConfig
import com.aistra.hail.HailApp.Companion.app
import com.aistra.hail.utils.HPackages
import com.aistra.hail.utils.PackageReadbackIdentity

/** Pure routing policy: never silently enable an existing hard-disabled app. */
internal object RebootSafePolicy {
    enum class Route { ORIGINAL, SUSPEND, REFUSE }

    fun route(frozen: Boolean, enabled: Boolean, managed: Boolean, supported: Boolean,
              installed: Boolean, appEnabled: Boolean, suspended: Boolean,
              tracked: Boolean, launchable: Boolean, essential: Boolean): Route {
        if (!installed) return Route.ORIGINAL
        if (frozen && enabled && managed && essential) return Route.REFUSE
        if (supported && appEnabled && suspended && (tracked || (enabled && managed))) return Route.SUSPEND
        if (!frozen || !enabled || !managed || !appEnabled) return Route.ORIGINAL
        if (!supported || !launchable) return Route.REFUSE
        return Route.SUSPEND
    }
}

/** Records the freeze method before submitting a suspension so the toggle can later be
 * turned off without stranding an app. Android's installed/suspended state is authoritative. */
internal object RebootSafeFreeze {
    private const val TRACKED = "reboot_safe_suspensions_v1"
    private const val DISABLE_FALLBACKS = "reboot_safe_disable_fallbacks_v1"
    private const val PENDING_DISABLE_FALLBACKS = "reboot_safe_pending_disable_fallbacks_v1"
    private val preferences get() = PreferenceManager.getDefaultSharedPreferences(app)
    private val supported get() = Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q

    @Synchronized fun tracked(): Set<String> = preferences.getStringSet(TRACKED, emptySet())?.toSet().orEmpty()

    /** Only readback-verified ordinary freezes are presented as fallback freezes. */
    @Synchronized fun disabledFallbacks(): Set<String> =
        preferences.getStringSet(DISABLE_FALLBACKS, emptySet())?.toSet().orEmpty()

    @Synchronized fun pendingDisabledFallbacks(): Set<String> =
        preferences.getStringSet(PENDING_DISABLE_FALLBACKS, emptySet())?.toSet().orEmpty()

    /** Preserve provenance before the write; a process death must not imply native offline recovery. */
    @Synchronized fun beginDisableFallback(packages: Set<String>): Boolean = packages.isEmpty() ||
        preferences.edit().putStringSet(PENDING_DISABLE_FALLBACKS, pendingDisabledFallbacks() + packages).commit()

    @Synchronized fun settleDisableFallback(verified: Set<String>, cleared: Set<String> = emptySet()): Boolean {
        if (verified.isEmpty() && cleared.isEmpty()) return true
        return preferences.edit()
            .putStringSet(DISABLE_FALLBACKS, (disabledFallbacks() - cleared) + verified)
            .putStringSet(PENDING_DISABLE_FALLBACKS, pendingDisabledFallbacks() - verified - cleared)
            .putStringSet(TRACKED, tracked() - verified)
            .commit()
    }

    @Synchronized fun forgetDisabledFallbacks(packages: Set<String>): Boolean {
        if (packages.isEmpty()) return true
        return preferences.edit()
            .putStringSet(DISABLE_FALLBACKS, disabledFallbacks() - packages)
            .putStringSet(PENDING_DISABLE_FALLBACKS, pendingDisabledFallbacks() - packages)
            .commit()
    }

    @Synchronized fun remember(packages: Set<String>): Boolean {
        if (packages.isEmpty()) return true
        val before = tracked()
        return before.containsAll(packages) || preferences.edit().putStringSet(TRACKED, before + packages).commit()
    }

    @Synchronized fun forget(packages: Set<String>) {
        if (packages.isEmpty()) return
        val before = tracked()
        if (before.any(packages::contains)) preferences.edit().putStringSet(TRACKED, before - packages).commit()
    }

    private fun suspended(info: ApplicationInfo) =
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.N && info.flags and ApplicationInfo.FLAG_SUSPENDED != 0

    fun isRecoverableSuspension(info: ApplicationInfo): Boolean =
        supported && info.enabled && suspended(info) &&
            (info.packageName in tracked() || (HailData.rebootSafeFreezing && info.packageName in HailData.selection.packages))

    fun offlineRecoveryAllowed(pkg: String, mode: String): Boolean =
        supported && mode.startsWith(HailData.SHIZUKU) && pkg != BuildConfig.APPLICATION_ID &&
            pkg !in disabledFallbacks() && pkg !in pendingDisabledFallbacks() &&
            (pkg in tracked() || (HailData.rebootSafeFreezing && pkg in HailData.selection.packages))

    fun route(pkg: String, frozen: Boolean, enabled: Boolean, tracked: Set<String>): RebootSafePolicy.Route {
        val info = HPackages.getApplicationInfoOrNull(pkg, HPackages.INSTALLED_FOR_USER)
        val managed = pkg in HailData.selection.packages
        val installed = PackageReadbackIdentity.matches(pkg, info?.packageName, info?.uid, HPackages.myUserId)
        val appEnabled = info?.enabled == true && !HPackages.isHidden(info)
        val protect = frozen && enabled && managed && isEssential(pkg)
        val launchable = frozen && enabled && managed && appEnabled && !protect &&
            HPackages.hasLauncherActivity(pkg) == true
        return RebootSafePolicy.route(frozen, enabled, managed, supported, installed, appEnabled,
            info?.let(::suspended) == true, pkg in tracked, launchable, protect)
    }

    internal fun isEssential(pkg: String): Boolean {
        if (pkg in setOf(BuildConfig.APPLICATION_ID, "android", "com.android.shell",
                "com.android.settings", "com.android.systemui", "moe.shizuku.privileged.api")) return true
        val home = runCatching {
            app.packageManager.resolveActivity(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME),
                android.content.pm.PackageManager.MATCH_DEFAULT_ONLY)?.activityInfo?.packageName
        }.getOrNull()
        return pkg == home
    }

    fun launchIntent(pkg: String): Intent? = app.packageManager.getLaunchIntentForPackage(pkg)
        ?: listOf(Intent.CATEGORY_INFO, Intent.CATEGORY_LAUNCHER).firstNotNullOfOrNull { category ->
            val query = Intent(Intent.ACTION_MAIN).addCategory(category).setPackage(pkg)
            app.packageManager.queryIntentActivities(query, 0).firstOrNull {
                it.activityInfo?.let { activity -> activity.packageName == pkg && activity.exported && activity.enabled } == true
            }?.activityInfo?.let { activity ->
                query.setClassName(pkg, activity.name).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
        }

    fun combine(results: List<FreezeResult>): FreezeResult {
        if (results.size == 1) return results.single()
        return FreezeResult(
            changed = results.flatMap { it.changed }.toSet(),
            unchanged = results.flatMap { it.unchanged }.toSet(),
            missing = results.flatMap { it.missing }.toSet(),
            failed = results.flatMap { it.failed }.toSet(),
            notInstalled = results.flatMap { it.notInstalled }.toSet(),
            failureReasons = results.flatMap { it.failureReasons.entries }.associate { it.key to it.value },
            retainedSettings = results.flatMap { it.retainedSettings }.toSet(),
            firewallFailures = results.flatMap { it.firewallFailures.entries }.associate { it.key to it.value },
            previouslyFrozen = results.flatMap { it.previouslyFrozen }.toSet(),
            recoveryFallbacks = results.flatMap { it.recoveryFallbacks }.toSet()
        )
    }
}
