package com.aistra.hail.firewall.firewall

/** A missing/stale confirmation never grants or renews an exemption. */
internal object ForegroundPolicy {
    fun confirmed(candidate: String?, confirmation: String?, unlocked: Boolean): String? =
        candidate?.takeIf { unlocked && it.isNotBlank() && it == confirmation }

    fun mayRenew(current: String?, confirmation: String?, unlocked: Boolean): Boolean =
        current != null && confirmed(current, confirmation, unlocked) != null

    /** A lost reply may represent a live temporary allow. Restore unrelated debt first. */
    fun mayGrantWithPending(pending: Set<String>, requested: Set<String>): Boolean =
        requested.isNotEmpty() && requested.containsAll(pending)

    /** A new selection or rule mode must be evaluated even if the focused app did not change. */
    fun needsPolicyReevaluation(current: String?, observed: String, appliedRevision: Long, revision: Long): Boolean =
        current != observed || appliedRevision != revision

    enum class ChainAction { KEEP, RESTORE, UNVERIFIED, SKIP }
    fun chainAction(livePolicy: Boolean, observed: Boolean?): ChainAction = when {
        !livePolicy -> ChainAction.SKIP
        observed == null -> ChainAction.UNVERIFIED
        observed -> ChainAction.KEEP
        else -> ChainAction.RESTORE
    }
}
