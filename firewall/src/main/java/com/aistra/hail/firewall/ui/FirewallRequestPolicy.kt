package com.aistra.hail.firewall.ui

import com.aistra.hail.firewall.FirewallMode

/** No setting changes until the request still matches what the user saw. */
internal object FirewallRequestPolicy {
    fun needsConfirmation(mode: FirewallMode, skip: Boolean) = mode == FirewallMode.DEFAULT && !skip

    fun canEnable(expected: Map<String, Int>, current: Map<String, Int>, stored: Set<String>,
                  resumed: Boolean, busy: Boolean, enabled: Boolean): Boolean =
        resumed && !busy && !enabled && expected.isNotEmpty() && expected == current && stored == expected.keys

    enum class Permission { OVERLAY, NOTIFICATIONS, APPLY }

    fun next(floating: Boolean, overlayGranted: Boolean, notificationsGranted: Boolean): Permission = when {
        floating && !overlayGranted -> Permission.OVERLAY
        !notificationsGranted -> Permission.NOTIFICATIONS
        else -> Permission.APPLY
    }
}
