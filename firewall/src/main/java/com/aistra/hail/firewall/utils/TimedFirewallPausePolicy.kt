package com.aistra.hail.firewall.utils

/** No timer or saved UID authorizes a mutation: restoration always confirms identity and policy. */
internal object TimedFirewallPausePolicy {
    enum class Phase { PAUSING, PAUSED, RESTORING, IDENTITY_CHANGED, POLICY_CHANGED }
    enum class Action { KEEP_PAUSED, FINISH_PAUSE, RESTORE, WAIT_FOR_IDENTITY, IDENTITY_CHANGED, POLICY_CHANGED }

    data class Record(val key: String, val uid: Int, val installation: String, val policy: String,
        val createdElapsed: Long, val expiresElapsed: Long, val boot: Int, val phase: Phase = Phase.PAUSING) {
        fun expired(currentBoot: Int, now: Long): Boolean =
            currentBoot < 0 || currentBoot != boot || now < createdElapsed || now >= expiresElapsed

        fun remaining(currentBoot: Int, now: Long): Long =
            if (expired(currentBoot, now)) 0L else expiresElapsed - now
    }

    fun action(record: Record, currentBoot: Int, now: Long, policy: String, installation: String?,
        forceRestore: Boolean = false): Action = when {
        policy != record.policy || record.phase == Phase.POLICY_CHANGED -> Action.POLICY_CHANGED
        installation == null -> Action.WAIT_FOR_IDENTITY
        installation != record.installation -> Action.IDENTITY_CHANGED
        forceRestore || record.expired(currentBoot, now) || record.phase == Phase.RESTORING -> Action.RESTORE
        record.phase == Phase.IDENTITY_CHANGED -> Action.IDENTITY_CHANGED
        record.phase == Phase.PAUSING -> Action.FINISH_PAUSE
        else -> Action.KEEP_PAUSED
    }

    fun mayRelease(aliases: Set<String>, selectedManual: Set<String>, independentOwners: Set<String>): Boolean =
        aliases.isNotEmpty() && aliases.none { it in selectedManual || it in independentOwners }

    /** Phase changes belong to the same request; a removed or replaced lease is never resurrected. */
    fun sameRequest(current: Record?, expected: Record): Boolean =
        current != null && current.copy(phase = expected.phase) == expected
}
