package com.aistra.hail.firewall.trackers

import com.aistra.hail.firewall.FirewallMode

/** A positive static match may extend an opted-in, active deny list; it never creates global intent. */
internal object TrackerAutomationPolicy {
    fun eligible(
        optedIn: Boolean,
        automaticScanning: Boolean,
        complete: Boolean,
        newOrUpdated: Boolean,
        excluded: Boolean,
        categories: Set<TrackerCategory>,
        configuredCategories: Set<TrackerCategory>,
        manualIntent: Boolean,
        firewallEnabled: Boolean,
        pendingProfile: Boolean,
        mode: FirewallMode,
        uid: Int,
        ownUid: Int,
        isSystem: Boolean,
        singlePackageUid: Boolean,
    ): Boolean = optedIn && automaticScanning && complete && newOrUpdated && !excluded &&
        categories.any { it in configuredCategories } && manualIntent && firewallEnabled &&
        !pendingProfile && mode != FirewallMode.WHITELIST && mode != FirewallMode.FOCUS_TRACKER &&
        uid >= 0 && uid % 100_000 >= 10_000 && uid != ownUid && !isSystem && singlePackageUid
}
