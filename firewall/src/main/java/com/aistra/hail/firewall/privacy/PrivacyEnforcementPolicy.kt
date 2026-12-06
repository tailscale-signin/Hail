package com.aistra.hail.firewall.privacy

/** Pure decisions shared by enforcement and its fault-injection tests. */
object PrivacyEnforcementPolicy {
    const val EVIDENCE_TTL_MS = 30_000L
    fun evidenceCurrent(observedAt: Long, now: Long, sameGeneration: Boolean): Boolean =
        sameGeneration && observedAt >= 0 && now >= observedAt && now - observedAt <= EVIDENCE_TTL_MS
    fun mayLaunch(required: Boolean, verified: Boolean, strict: Boolean): Boolean = !required || verified || !strict
    fun mayRelease(aliases: Set<String>, otherLockdown: Set<String>, manual: Set<String>, frozen: Set<String>): Boolean =
        aliases.isNotEmpty() && aliases.none { it in otherLockdown || it in manual || it in frozen }
    fun resultStatus(requested: Int, verified: Int, pending: Int, available: Boolean): ProtectionStatus = when {
        requested == 0 && pending == 0 -> ProtectionStatus.INACTIVE
        !available -> ProtectionStatus.UNAVAILABLE
        verified == requested && pending == 0 -> ProtectionStatus.VERIFIED
        else -> ProtectionStatus.PARTIAL
    }
}

enum class ProtectionStatus { UNVERIFIED, VERIFIED, PARTIAL, UNAVAILABLE, INACTIVE }
data class ProtectionSnapshot(
    val status: ProtectionStatus = ProtectionStatus.UNVERIFIED,
    val requestedCount: Int = 0, val verifiedCount: Int = 0, val failedCount: Int = 0, val pendingCount: Int = 0,
    val checkedAtElapsedRealtime: Long? = null,
    val detail: String = "Check selected protection to obtain fresh evidence.",
    val launchGuardEnabled: Boolean = true, val strictLaunch: Boolean = true, val lockdownCount: Int = 0
)
data class LaunchProtectionResult(val allowed: Boolean, val verified: Boolean, val message: String? = null, val required: Boolean = false)
data class LockdownNetworkResult(val verified: Set<String> = emptySet(), val failed: Map<String, String> = emptyMap())
