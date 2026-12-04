package com.aistra.hail.firewall.model

import com.aistra.hail.firewall.utils.AppIds
import com.aistra.hail.firewall.utils.AppKey

data class AppInfo(
    val appName: String,
    val packageName: String,
    val isSelected: Boolean = false,
    val isSystem: Boolean = false,
    val isFavorite: Boolean = false,
    val installTime: Long = 0,
    val appFirewallMode: Int = 0,
    val userId: Int = 0,
    val uid: Int = -1,
    val hasInternet: Boolean = true,
    val vpnLocked: Boolean = false
) {

    val isSelectable: Boolean get() = hasInternet && AppIds.isBlockable(uid) && !vpnLocked

    fun isSelectableIn(whitelist: Boolean): Boolean =
        isSelectable && (!whitelist || AppIds.isImplicitlyBlockable(uid))

    val key: String get() = AppKey.of(userId, packageName)
}
