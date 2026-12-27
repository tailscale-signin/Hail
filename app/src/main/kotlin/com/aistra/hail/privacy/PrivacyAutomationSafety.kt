package com.aistra.hail.privacy

import android.content.Context
import android.media.AudioManager
import com.aistra.hail.app.HailData
import com.aistra.hail.app.RiskLevel
import com.aistra.hail.services.AutoFreezeService
import com.aistra.hail.utils.AppRisks
import com.aistra.hail.utils.HPackages
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

internal object PrivacyAutomationSafety {
    suspend fun selected(): Set<String> = withContext(Dispatchers.Main.immediate) {
        HailData.checkedList.filterNot { it.whitelisted }.mapTo(linkedSetOf()) { it.packageName }
    }
    /** A global media/call signal conservatively pauses automation without reading content. */
    fun busy(context: Context): Boolean {
        return try {
            val audio = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager ?: return true
            audio.isMusicActive || audio.mode != AudioManager.MODE_NORMAL
        } catch (_: RuntimeException) { true }
    }
    fun key(context: Context, pkg: String): String = com.aistra.hail.firewall.utils.AppKey.of(
        context.applicationInfo.uid / 100_000, pkg)
    suspend fun eligible(context: Context, candidates: Set<String>, foreground: Set<String>): Set<String> =
        withContext(Dispatchers.IO) {
            val selected = selected()
            if (busy(context)) return@withContext emptySet()
            val notifications = AutoFreezeService.notifyingPackages().orEmpty()
            val risks = AppRisks.snapshot(context)
            // A UID network rule affects every package sharing it, including a visible sibling.
            val foregroundUids = foreground.mapNotNullTo(hashSetOf()) {
                HPackages.getApplicationInfoOrNull(it, HPackages.INSTALLED_FOR_USER)?.uid
            }
            candidates.filterTo(linkedSetOf()) { pkg ->
                val info = HPackages.getApplicationInfoOrNull(pkg, HPackages.INSTALLED_FOR_USER)
                info != null && PrivacyAutomationPolicy.mayFreeze(pkg in selected, false,
                    info.uid % 100_000 < 10_000 || risks.classify(info).level == RiskLevel.UNSAFE,
                    info.uid == context.applicationInfo.uid ||
                        com.aistra.hail.firewall.utils.ShizukuPackageResolver.isShizukuPackage(context, pkg),
                    pkg in foreground || info.uid in foregroundUids, pkg in notifications)
            }
        }
    fun identity(context: Context, pkg: String): String? =
        (installation(context, pkg) as? InstallationRead.Present)?.identity

    fun installation(context: Context, pkg: String): InstallationRead = try {
        @Suppress("DEPRECATION")
        val info = context.packageManager.getPackageInfo(pkg, android.content.pm.PackageManager.MATCH_DISABLED_COMPONENTS or
            android.content.pm.PackageManager.MATCH_UNINSTALLED_PACKAGES)
        info.applicationInfo?.let { InstallationRead.Present("${it.uid}:${info.firstInstallTime}") }
            ?: InstallationRead.Unavailable
    } catch (_: RuntimeException) { InstallationRead.Unavailable }
      catch (_: android.content.pm.PackageManager.NameNotFoundException) { InstallationRead.Removed }
}
