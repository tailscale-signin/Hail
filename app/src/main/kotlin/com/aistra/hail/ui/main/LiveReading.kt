package com.aistra.hail.ui.main

/**
 * In-memory consent, scoped to one Preview activity. Caller invokes all methods on main.
 * No polling, no tokens from the device and no settings writes. A delayed result must
 * belong to the current request, activity visibility window and consent interval.
 */
internal class LiveReading {
    class Request(val token: String, val issued: Long)
    private var expiresAt = 0L
    private var active: Request? = null
    private var record: String? = null
    fun allow(now: Long) {
        discard()
        expiresAt = now + 15 * 60_000L
    }
    fun allowed(now: Long) = now >= 0L && now < expiresAt
    fun discard() { active = null; record = null }
    fun revoke() { expiresAt = 0L; discard() }
    fun request(token: String, now: Long): Request? {
        if (!allowed(now) || !token.matches(Regex("[a-f0-9]{32}"))) return null
        active?.let {
            // A retry gets a new identifier. Do not let a timed-out caller block it.
            val hold = if (token == it.token) 12_000L else 8_000L
            if (now - it.issued in 0L..hold) return null
        }
        discard()
        return Request(token, now).also { active = it }
    }
    fun publish(ticket: Request, value: String, now: Long) {
        if (active === ticket && allowed(now) && now - ticket.issued in 0L..12_000L &&
            value.length in 1..8192) record = value
    }
    fun take(token: String, now: Long): String? {
        val request = active ?: return null
        if (!allowed(now) || now - request.issued !in 0L..12_000L) {
            discard()
            return null
        }
        if (request.token != token) return null
        return record?.also { discard() }
    }
}
