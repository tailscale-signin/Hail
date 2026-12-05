package com.aistra.hail.firewall.utils

/** Manual intent controls the switch. Automatic ownership and cleanup are separate evidence. */
internal data class FirewallControlState(
    val manualIntent: Boolean,
    val busy: Boolean,
    val protection: FirewallProtectionState,
    val verified: Int,
    val pending: Int,
    val pendingChain: Boolean,
    val automaticVerified: Int,
    val automaticPresent: Boolean
) {
    enum class Status { UPDATING, ON, PARTIAL, RECOVERING, FAILED, OFF, CLEANUP_PENDING }

    val status: Status get() = when {
        busy -> Status.UPDATING
        !manualIntent && (pending > 0 || pendingChain) -> Status.CLEANUP_PENDING
        !manualIntent -> Status.OFF
        protection == FirewallProtectionState.RECOVERING -> Status.RECOVERING
        protection == FirewallProtectionState.FAILED -> Status.FAILED
        pending > 0 || pendingChain || protection == FirewallProtectionState.PARTIAL -> Status.PARTIAL
        else -> Status.ON
    }
}
