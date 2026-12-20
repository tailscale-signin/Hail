package com.aistra.hail.rog.power

internal data class SelectionResult(val changed: Int, val unchanged: Int, val skipped: Int)

/** Plan one atomic policy edit. Device commands are never part of saving a selection. */
internal object BatterySelection {
    data class Edit(val apps: List<ManagedApp>, val result: SelectionResult)

    fun edit(saved: List<ManagedApp>, packages: Collection<String>, enabled: Boolean,
             resolve: (String) -> ManagedApp?): Edit {
        val byPackage = saved.associateByTo(linkedMapOf()) { it.pkg }
        var changed = 0
        var unchanged = 0
        var skipped = 0
        for (pkg in packages.distinct()) {
            val old = byPackage[pkg]
            if (!enabled) {
                if (old?.enabled != true) unchanged++ else {
                    // Retain identity until any restriction Hail owns has been restored.
                    byPackage[pkg] = old.copy(enabled = false, exemptUntil = 0)
                    changed++
                }
                continue
            }
            val current = resolve(pkg)
            if (current == null || current.pkg != pkg) {
                skipped++
            } else if (old != null && old.sameInstall(current)) {
                // Adding a mixed selection must preserve existing pauses and external ownership.
                if (old.enabled) unchanged++ else {
                    byPackage[pkg] = old.copy(enabled = true, exemptUntil = 0)
                    changed++
                }
            } else {
                byPackage[pkg] = current
                changed++
            }
        }
        return Edit(byPackage.values.toList(), SelectionResult(changed, unchanged, skipped))
    }
}

internal fun ManagedApp.sameInstall(other: ManagedApp) =
    pkg == other.pkg && uid == other.uid && installed == other.installed
