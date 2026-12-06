package com.aistra.hail.privacy

import android.content.ActivityNotFoundException
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build

/**
 * Hands an explicit user review to Android. There are no setters, grants, consent bypasses,
 * provisioning actions, hidden profile APIs, or app-op commands in this facade.
 */
object PrivacySettings {
    fun isAvailable(context: Context, destination: PrivacySettingsDestination, packageName: String? = null): Boolean =
        intents(destination, packageName).any { resolveSystemActivity(context, it) != null }

    fun open(context: Context, destination: PrivacySettingsDestination, packageName: String? = null): Boolean {
        for (candidate in intents(destination, packageName)) {
            val resolved = resolveSystemActivity(context, candidate) ?: continue
            try {
                context.startActivity(resolved.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                return true
            } catch (_: ActivityNotFoundException) {
                // Vendor settings may advertise a screen that is not usable on this profile.
            } catch (_: SecurityException) {
                // Fall back to a less specific Android Settings screen, never to a privilege grant.
            }
        }
        return false
    }

    private fun intents(destination: PrivacySettingsDestination, packageName: String?): List<Intent> =
        PrivacySettingsPolicy.actions(destination, Build.VERSION.SDK_INT, packageName != null).map { action ->
            Intent(action).apply {
                if (action == PrivacySettingsPolicy.APP_DETAILS && packageName != null) {
                    data = Uri.fromParts("package", packageName, null)
                }
            }
        }

    private fun resolveSystemActivity(context: Context, intent: Intent): Intent? = try {
        val packageManager = context.packageManager
        @Suppress("DEPRECATION")
        val default = packageManager.resolveActivity(intent, PackageManager.MATCH_DEFAULT_ONLY)
        @Suppress("DEPRECATION")
        val candidates = packageManager.queryIntentActivities(intent, PackageManager.MATCH_DEFAULT_ONLY)
        val activity = (listOfNotNull(default) + candidates).firstOrNull { candidate ->
            val info = candidate.activityInfo ?: return@firstOrNull false
            info.exported && info.enabled && info.applicationInfo.enabled &&
                info.applicationInfo.flags and (ApplicationInfo.FLAG_SYSTEM or ApplicationInfo.FLAG_UPDATED_SYSTEM_APP) != 0 &&
                // The generic ResolverActivity is not the Settings destination we requested.
                candidate in candidates
        }?.activityInfo
        activity?.let { Intent(intent).setComponent(ComponentName(it.packageName, it.name)) }
    } catch (_: RuntimeException) {
        null
    }
}

