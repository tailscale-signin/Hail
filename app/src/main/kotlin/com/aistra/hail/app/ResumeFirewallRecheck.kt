package com.aistra.hail.app

/** Rate-limit only opportunistic Home resumes, not explicit requests or package/backend events. */
internal class ResumeFirewallRecheck {
    private var lastAt = -1L

    @Synchronized fun admit(now: Long): Boolean {
        if (lastAt >= 0L && now >= lastAt && now - lastAt < INTERVAL_MS) return false
        lastAt = now
        return true
    }

    companion object { const val INTERVAL_MS = 30_000L }
}
