package com.aistra.hail.app

/** Snapshot for background readers. Neither the UI list nor any mutable AppInfo escapes. */
internal class ManagedSelection(apps: Collection<AppInfo>) {
    val packages: Set<String> = apps.mapTo(linkedSetOf()) { it.packageName }
    val whitelisted: Set<String> = apps.filter { it.whitelisted }.mapTo(hashSetOf()) { it.packageName }

    fun allowsAutoFreeze(targets: Collection<String>) =
        targets.all { it in packages && it !in whitelisted }
}
