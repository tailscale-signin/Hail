package com.aistra.hail.firewall.privacy

import com.aistra.hail.firewall.FirewallMode
import com.aistra.hail.firewall.firewall.FirewallTargets
import com.aistra.hail.firewall.utils.AppKey
import org.json.JSONObject

/** Current identity and a per-app cooldown live only in memory; no persistent launch history. */
internal class FirewallLaunchPolicy {
    data class Ticket(val key: String, val revision: Long)

    private var foreground: String? = null
    private var revision = 0L
    private val lastShownAtByApp = mutableMapOf<String, Long>()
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

    /** Skip expensive rule readback when a toast cannot be displayed yet. */
    @Synchronized fun canDisplay(ticket: Ticket, now: Long): Boolean {
        lastShownAtByApp.entries.removeAll { (_, shownAt) -> now >= shownAt && now - shownAt >= COOLDOWN_MS }
        return isCurrent(ticket) && lastShownRevision != ticket.revision && ticket.key !in lastShownAtByApp
    }

    /** Consume the per-app cooldown only after fresh protection evidence passes. */
    @Synchronized fun takeForDisplay(ticket: Ticket, now: Long): Boolean {
        if (!canDisplay(ticket, now)) return false
        lastShownAtByApp[ticket.key] = now
        lastShownRevision = ticket.revision
        return true
    }

    @Synchronized fun reset() {
        foreground = null
        revision++
        // Switching off notifications invalidates pending tickets, not a cooldown
        // for an app we already notified about during this process.
    }

    companion object {
        const val COOLDOWN_MS = 60_000L

        /** HOME is a different Android role from ordinary LAUNCHER app icons. */
        fun isNonLauncher(key: String, homePackages: Set<String>?): Boolean =
            homePackages != null && AppKey.packageOf(key) !in homePackages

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
