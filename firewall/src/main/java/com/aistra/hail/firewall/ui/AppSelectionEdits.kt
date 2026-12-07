package com.aistra.hail.firewall.ui

import com.aistra.hail.firewall.model.AppInfo

/** Selection edits retain concurrently saved rules and keep shared-UID enforcement explicit. */
internal object AppSelectionEdits {
    fun merge(current: Set<String>, desired: Set<String>, changedKeys: Set<String>): Set<String> =
        (current - changedKeys) + desired.intersect(changedKeys)

    fun targets(apps: List<AppInfo>, chosen: List<AppInfo>, whitelist: Boolean): Set<String> {
        val keys = chosen.mapTo(mutableSetOf()) { it.key }
        val uids = chosen.map { it.uid }.filterTo(mutableSetOf()) { it >= 0 }
        return apps.filter { it.isSelectableIn(whitelist) && (it.key in keys || it.uid in uids) }
            .mapTo(linkedSetOf()) { it.key }
    }
}
