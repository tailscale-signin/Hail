package com.aistra.hail.firewall.ui

import com.aistra.hail.firewall.FirewallMode
import com.aistra.hail.firewall.firewall.FirewallTargets

/** Pure policy edit: never changes selection or silently converts allow-list/focus semantics. */
object AppRuleEdits {
    data class Plan(val mode: FirewallMode, val appModes: Map<String, Int>)

    fun plan(current: FirewallMode, selected: Set<String>, saved: Map<String, Int>,
             targets: Set<String>, appMode: Int): Plan {
        require(appMode in setOf(FirewallTargets.APP_MODE_INHERIT,
            FirewallTargets.APP_MODE_SMART_FOREGROUND, FirewallTargets.APP_MODE_SCREEN_LOCK))
        val convert = current !in setOf(FirewallMode.HYBRID, FirewallMode.WHITELIST, FirewallMode.FOCUS_TRACKER)
        val result = saved.toMutableMap()
        if (convert) {
            val previous = when (current) {
                FirewallMode.SCREEN_LOCK_MODE -> FirewallTargets.APP_MODE_SCREEN_LOCK
                FirewallMode.SMART_FOREGROUND -> FirewallTargets.APP_MODE_SMART_FOREGROUND
                else -> FirewallTargets.APP_MODE_INHERIT
            }
            // Includes selections absent from the current filter/profile inventory.
            selected.forEach { key ->
                if (previous == FirewallTargets.APP_MODE_INHERIT) result.remove(key) else result[key] = previous
            }
        }
        targets.forEach { key ->
            if (appMode == FirewallTargets.APP_MODE_INHERIT) result.remove(key) else result[key] = appMode
        }
        return Plan(if (convert) FirewallMode.HYBRID else current, result)
    }
}
