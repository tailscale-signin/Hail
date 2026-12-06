package com.aistra.hail.firewall.privacy

import com.aistra.hail.firewall.FirewallMode
import com.aistra.hail.firewall.firewall.FirewallTargets
import org.json.JSONObject

/** Current identity and a short duplicate-suppression window live only in memory, never history. */
internal class FirewallLaunchPolicy {
    data class Ticket(val key: String, val revision: Long)

    private var foreground: String? = null
    private var revision = 0L
    private var lastShownKey: String? = null
    private var lastShownAt = -1L
    private var lastShownRevision = -1L

    @Synchronized fun observe(key: String?): Ticket? {
        val next = key?.takeIf(String::isNotBlank)
        if (next == foreground) return null
        foreground = next
        revision++
        return next?.let { Ticket(it, revision) }
    }

    @Synchronized fun isCurrent(ticket: Ticket): Boolean =
        ticket.revision == revision && ticket.key == foreground

    /** A successful Hail launch is a new event even if an external observer is unavailable. */
    @Synchronized fun launched(key: String): Ticket {
        foreground = key
        revision++
        return Ticket(key, revision)
    }

    /** Coalesce the trusted launch callback with a task-stack callback for that same launch. */
    @Synchronized fun takeForDisplay(ticket: Ticket, now: Long): Boolean {
        if (!isCurrent(ticket)) return false
        if (lastShownRevision == ticket.revision) return false
        if (lastShownKey == ticket.key && lastShownAt >= 0 && now >= lastShownAt && now - lastShownAt < 1_000L) return false
        lastShownKey = ticket.key
        lastShownAt = now
        lastShownRevision = ticket.revision
        return true
    }

    @Synchronized fun reset() {
        foreground = null; revision++; lastShownKey = null; lastShownAt = -1L; lastShownRevision = -1L
    }

    companion object {
        /** A temporary deny cannot make a conditional app policy an Always policy. */
        fun hasUnconditionalScope(modeName: String?, appModesJson: String?, key: String,
                                  meteredOnly: Boolean): Boolean {
            if (meteredOnly) return false
            val mode = FirewallMode.entries.firstOrNull { it.name == modeName } ?: return false
            if (mode !in setOf(FirewallMode.DEFAULT, FirewallMode.ADAPTIVE, FirewallMode.WHITELIST,
                    FirewallMode.HYBRID)) return false
            return runCatching {
                val modes = JSONObject(appModesJson ?: return false)
                if (!modes.has(key)) true else {
                    val appMode = modes.get(key)
                    appMode is Number && appMode.toDouble() == FirewallTargets.APP_MODE_INHERIT.toDouble()
                }
            }.getOrDefault(false)
        }

        fun mayShow(enabled: Boolean, current: Boolean, candidate: Boolean, freshDeny: Boolean,
                    matchingForeground: Boolean, unlocked: Boolean): Boolean =
            enabled && current && candidate && freshDeny && matchingForeground && unlocked

        /** Toast-only monitoring is optional and cannot keep a stopped manual firewall alive. */
        fun observeExternal(enabled: Boolean, manualRequested: Boolean, manualEnabled: Boolean,
                            hasVerifiedBlocks: Boolean): Boolean =
            enabled && manualRequested && manualEnabled && hasVerifiedBlocks
    }
}
