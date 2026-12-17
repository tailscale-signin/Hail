package com.aistra.hail.firewall.trackers

import android.content.Context
import android.os.Build
import com.aistra.hail.firewall.firewall.PerUidFirewall
import com.aistra.hail.firewall.privacy.PrivacyEnforcementCoordinator
import com.aistra.hail.firewall.profiles.ProfilesStore
import com.aistra.hail.firewall.ui.FirewallOperations
import com.aistra.hail.firewall.ui.MainActivity
import com.aistra.hail.firewall.utils.AppKey
import com.aistra.hail.firewall.utils.FirewallControlRequests
import com.aistra.hail.firewall.utils.FirewallUtils
import com.aistra.hail.firewall.utils.ManualFirewallState
import com.aistra.hail.firewall.utils.ShizukuPackageResolver
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

internal object TrackerAutoRules {
    suspend fun apply(context: Context, packageName: String, userId: Int,
        result: TrackerScanner.ScanResult.Success, newOrUpdated: Boolean, isSystem: Boolean): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R || !newOrUpdated || !result.complete || result.installationStamp.isBlank() ||
            !TrackerPreferences.autoFirewallEnabled(context) || packageName == context.packageName ||
            ShizukuPackageResolver.isShizukuPackage(context, packageName)) return false
        val expectedUid = result.inspection?.uid ?: return false
        val key = AppKey.of(userId, packageName)
        val preferences = context.getSharedPreferences(MainActivity.PREF_NAME, Context.MODE_PRIVATE)
        val categories = result.trackers.flatMapTo(linkedSetOf(), ::categoriesOf)
        fun eligible(singlePackageUid: Boolean) = TrackerAutomationPolicy.eligible(
            TrackerPreferences.autoFirewallEnabled(context), TrackerPreferences.automaticScanning(context),
            result.complete, newOrUpdated, TrackerPreferences.isExcluded(context, packageName, userId),
            categories, TrackerPreferences.autoFirewallCategories(context),
            ManualFirewallState.intent(preferences), FirewallUtils.loadFirewallEnabled(preferences),
            FirewallControlRequests.hasPendingProfile(preferences), FirewallUtils.firewallMode(preferences),
            expectedUid, context.applicationInfo.uid, isSystem, singlePackageUid)
        // An opted-in rule still must not probe a backend for an Off, excluded or unrelated app.
        if (!eligible(singlePackageUid = true)) return false
        val added = withContext(Dispatchers.IO) {
            FirewallUtils.stateLock.withLock {
                // Re-resolve installation identity. A stale cross-profile display cache is insufficient.
                if (PerUidFirewall.resolveUidChecked(context, key) != expectedUid) return@withLock false
                val peers = context.packageManager.getPackagesForUid(expectedUid)?.toSet()
                val singlePackageUid = peers == setOf(packageName) && result.inspection?.sharedUserId == null
                if (TrackerScanner.installationStamp(context, packageName, userId) != result.installationStamp)
                    return@withLock false
                // UI selection edits are synchronous on Main. Re-read and merge with no suspension
                // between the final consent check and commit, while also holding the policy lock.
                withContext(Dispatchers.Main.immediate) {
                    com.aistra.hail.firewall.utils.TimedFirewallPauses.withSelectionEdit edit@{
                        val cached = TrackerRepository.results.value[key] as? TrackerScanner.ScanResult.Success
                        if (!eligible(singlePackageUid) ||
                            cached?.installationStamp != result.installationStamp ||
                            cached?.databaseStamp != result.databaseStamp ||
                            TrackerRegistry.stampIfLoaded() != result.databaseStamp
                        ) return@edit false
                        val before = preferences.getStringSet(MainActivity.KEY_SELECTED_APPS, emptySet()).orEmpty().toSet()
                        if (key in before) return@edit false
                        val selected = before + key
                        PrivacyEnforcementCoordinator.invalidateEvidence()
                        if (!preferences.edit().putStringSet(MainActivity.KEY_SELECTED_APPS, selected)
                                .putInt(MainActivity.KEY_SELECTED_COUNT, selected.size).commit()) {
                            preferences.edit().putStringSet(MainActivity.KEY_SELECTED_APPS, before)
                                .putInt(MainActivity.KEY_SELECTED_COUNT, before.size).commit()
                            return@edit false
                        }
                        // A changed selection is no longer an exact saved profile.
                        ProfilesStore.setActiveProfileId(context, null)
                        true
                    }
                }
            }
        }
        if (added) {
            FirewallUtils.notifyProfileSurfaces(context)
            // The existing queue owns enforcement and truthful pending/verified state. A manual
            // Off accepted while scanning/queuing always wins through onlyIfRequested.
            FirewallOperations.refreshPolicy(context).await()
        }
        return added
    }
}
