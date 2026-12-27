package com.aistra.hail.firewall.ui

import com.aistra.hail.firewall.model.AppInfo
import com.aistra.hail.firewall.utils.AppKey

/** Selection edits retain concurrently saved rules and keep shared-UID enforcement explicit. */
internal object AppSelectionEdits {
    /** One readable work profile says nothing about packages in a locked or absent profile. */
    fun retainAfterScan(key: String, installed: Set<String>, scannedProfiles: Set<Int>): Boolean =
        key in installed || (AppKey.isSecondary(key) && AppKey.userIdOf(key) !in scannedProfiles)

    fun merge(current: Set<String>, desired: Set<String>, changedKeys: Set<String>): Set<String> =
        (current - changedKeys) + desired.intersect(changedKeys)

    /** A filtered request can have zero matches. Never fall back to all installed packages. */
    fun bulkChoices(all: List<AppInfo>, filtered: List<AppInfo>, narrowed: Boolean): List<AppInfo> =
        if (narrowed) filtered else all

    /** Package enumeration can finish after a profile switch, a favorite edit, or a tracker rule. */
    fun withChoices(
        apps: List<AppInfo>,
        selected: Set<String>,
        favorites: Set<String>,
        modes: Map<String, Int>
    ): List<AppInfo> = apps.map { app ->
        val key = app.key
        app.copy(isSelected = key in selected, isFavorite = key in favorites, appFirewallMode = modes[key] ?: 0)
    }

    fun targets(apps: List<AppInfo>, chosen: List<AppInfo>, whitelist: Boolean): Set<String> {
        val keys = chosen.mapTo(mutableSetOf()) { it.key }
        val uids = chosen.map { it.uid }.filterTo(mutableSetOf()) { it >= 0 }
        return apps.filter { it.isSelectableIn(whitelist) && (it.key in keys || it.uid in uids) }
            .mapTo(linkedSetOf()) { it.key }
    }
}
