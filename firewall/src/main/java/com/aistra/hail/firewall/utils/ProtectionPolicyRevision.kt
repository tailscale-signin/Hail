package com.aistra.hail.firewall.utils

import java.security.MessageDigest

/** Stable per-target policy identity. Evidence refreshes and unrelated app actions are excluded. */
internal object ProtectionPolicyRevision {
    fun of(key: String, selected: Boolean, manualRequested: Boolean, manualMode: String, appMode: Int,
        metered: Boolean, backend: String, perCopy: Boolean, owners: Set<ProtectionOwner>,
        automaticRevision: Long, pauseIdentity: String? = null): String = hash(buildString {
        append(key).append('|').append(selected).append('|').append(manualRequested)
        append('|').append(manualMode).append('|').append(appMode).append('|').append(metered)
        append('|').append(backend).append('|').append(perCopy)
        append('|').append(owners.sortedBy { it.name }).append('|').append(automaticRevision)
        append('|').append(pauseIdentity.orEmpty())
    })

    fun hash(value: String): String = MessageDigest.getInstance("SHA-256")
        .digest(value.toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it) }
}
