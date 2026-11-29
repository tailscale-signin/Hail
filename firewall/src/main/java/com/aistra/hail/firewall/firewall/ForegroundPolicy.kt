package com.aistra.hail.firewall.firewall

/** A missing/stale confirmation never grants or renews an exemption. */
internal object ForegroundPolicy {
    fun confirmed(candidate: String?, confirmation: String?, unlocked: Boolean): String? =
        candidate?.takeIf { unlocked && it.isNotBlank() && it == confirmation }

    fun mayRenew(current: String?, confirmation: String?, unlocked: Boolean): Boolean =
        current != null && confirmed(current, confirmation, unlocked) != null
}
