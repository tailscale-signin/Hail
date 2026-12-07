package com.aistra.hail.firewall.utils

/** Saved evidence from an earlier boot must not be presented as current verification. */
internal object FirewallEvidencePresentation {
    fun currentBootKeys(boot: Int, savedBoot: Int, keys: Set<String>): Set<String> =
        if (boot >= 0 && boot == savedBoot) keys else emptySet()

    fun status(intent: Boolean, boot: Int, savedBoot: Int, controlPending: Boolean,
        saved: FirewallProtectionState): FirewallProtectionState =
        if (intent && (boot < 0 || boot != savedBoot || controlPending)) FirewallProtectionState.RECOVERING
        else saved
}
