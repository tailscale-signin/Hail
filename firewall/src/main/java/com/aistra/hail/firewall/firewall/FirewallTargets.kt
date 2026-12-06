package com.aistra.hail.firewall.firewall

import com.aistra.hail.firewall.FirewallMode
import com.aistra.hail.firewall.utils.AppKey
import org.json.JSONObject

object FirewallTargets {

    const val APP_MODE_INHERIT = 0
    const val APP_MODE_SMART_FOREGROUND = 1
    const val APP_MODE_SCREEN_LOCK = 2

    fun parseAppModes(json: String?): Map<String, Int> {
        if (json.isNullOrBlank()) return emptyMap()
        return try {
            val obj = JSONObject(json)
            obj.keys().asSequence()
                .map { it to obj.optInt(it, APP_MODE_INHERIT) }
                .filter { it.second != APP_MODE_INHERIT }
                .toMap()
        } catch (e: Exception) {
            emptyMap()
        }
    }

    fun hybridBlocks(appMode: Int, isDeviceLocked: Boolean): Boolean = appMode != APP_MODE_SCREEN_LOCK || isDeviceLocked

    fun isForegroundManaged(mode: FirewallMode, appMode: Int): Boolean =
        mode == FirewallMode.SMART_FOREGROUND || (mode == FirewallMode.HYBRID && appMode == APP_MODE_SMART_FOREGROUND)

    fun allowsForegroundForUid(mode: FirewallMode, selectedSiblingModes: Collection<Int>): Boolean =
        selectedSiblingModes.isNotEmpty() && selectedSiblingModes.all { isForegroundManaged(mode, it) }

    fun followsScreenLock(mode: FirewallMode, appMode: Int): Boolean =
        mode == FirewallMode.SCREEN_LOCK_MODE || (mode == FirewallMode.HYBRID && appMode == APP_MODE_SCREEN_LOCK)

    fun effectiveBlockList(
        mode: FirewallMode,
        candidates: List<String>,
        isDeviceLocked: Boolean,
        appModes: Map<String, Int>
    ): List<String> = when (mode) {
        FirewallMode.SCREEN_LOCK_MODE -> if (isDeviceLocked) candidates else emptyList()
        FirewallMode.HYBRID -> candidates.filter {
            hybridBlocks(appModes[it] ?: APP_MODE_INHERIT, isDeviceLocked)
        }
        FirewallMode.FOCUS_TRACKER -> emptyList()
        else -> candidates
    }

    fun skipsBlockingAtEnable(mode: FirewallMode): Boolean = mode == FirewallMode.FOCUS_TRACKER

    fun canSwitchWhileEnabled(to: FirewallMode, hasSelection: Boolean): Boolean =
        hasSelection || to.allowsDynamicSelection()

    fun isMobileOnly(mobileOnly: Set<String>, key: String, perCopy: Boolean): Boolean =
        (if (perCopy) key else AppKey.packageOf(key)) in mobileOnly

    fun vpnTargets(blocked: Set<String>, mobileOnly: Set<String>, wifiOnly: Set<String>, mobile: Boolean, wifi: Boolean): Set<String> =
        blocked - (if (mobile) emptySet() else mobileOnly) - (if (wifi) emptySet() else wifiOnly)

    /** Restoring a VPN never revives canceled manual intent or changes privileged UID ownership. */
    fun vpnRestoreTargets(manualRequested: Boolean, enabled: Boolean, active: Set<String>): Set<String> =
        if (manualRequested && enabled) active.filterTo(mutableSetOf()) { !AppKey.isSecondary(it) } else emptySet()

    fun shouldBlockOnToggle(
        mode: FirewallMode,
        isSelected: Boolean,
        appMode: Int = APP_MODE_INHERIT,
        isDeviceLocked: Boolean = false
    ): Boolean = when (mode) {
        FirewallMode.WHITELIST -> !isSelected
        FirewallMode.HYBRID -> isSelected && hybridBlocks(appMode, isDeviceLocked)
        else -> isSelected
    }
}
