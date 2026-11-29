package com.aistra.hail.firewall.automation

import java.security.MessageDigest

/** Input validation for the opt-in external API. No shell text is accepted. */
object FirewallAutomationPolicy {
    const val EXTRA_TOKEN = "access_key"
    const val MAX_APPS = 5000
    private const val MAX_CSV_LENGTH = 262_144
    private val tokenPattern = Regex("[0-9a-f]{64}")
    private val packagePattern = Regex("[A-Za-z][A-Za-z0-9_]*(\\.[A-Za-z][A-Za-z0-9_]*)+")

    sealed interface Request {
        data class Control(val enabled: Boolean, val apps: List<String>?) : Request
        data class Profile(val id: String?, val name: String?, val forceEnable: Boolean) : Request
        data class Installed(val apps: List<String>) : Request
    }

    fun authorizes(enabled: Boolean, expected: String?, supplied: String?): Boolean =
        enabled && expected != null && supplied != null &&
            tokenPattern.matches(expected) && tokenPattern.matches(supplied) &&
            MessageDigest.isEqual(expected.toByteArray(Charsets.US_ASCII), supplied.toByteArray(Charsets.US_ASCII))

    fun parse(operation: String, values: Map<String, Any?>): Request? = when (operation) {
        "CONTROL" -> {
            val enabled = values["state"] as? Boolean
            val apps = if (values.containsKey("apps")) parseApps(values["apps"] as? String) else null
            if (enabled == null || (values.containsKey("apps") && apps == null)) null
            else Request.Control(enabled, apps)
        }
        "PROFILE" -> {
            val id = optionalText(values, "profile_id", 128)
            val name = optionalText(values, "profile", 256)
            val force = if (values.containsKey("force_enable")) values["force_enable"] as? Boolean else false
            if (force == null || (values.containsKey("profile_id") && id == null) ||
                (values.containsKey("profile") && name == null) || (id == null && name == null)) null
            else Request.Profile(id, name, force)
        }
        "APP_INSTALLED" -> parseApps(values["apps"] as? String)?.let { Request.Installed(it) }
        else -> null
    }

    fun parseApps(csv: String?): List<String>? {
        if (csv.isNullOrBlank() || csv.length > MAX_CSV_LENGTH) return null
        val entries = csv.split(',')
        if (entries.size > MAX_APPS) return null
        val normalized = ArrayList<String>(entries.size)
        for (entry in entries) {
            val key = entry.trim()
            val parts = key.split(':')
            if (parts.size !in 1..2) return null
            val user = if (parts.size == 2) parts[0].toIntOrNull() ?: return null else 0
            // Android UID construction must not overflow (userId * 100000 + appId).
            if (user !in 0..21473) return null
            val pkg = parts.last()
            if (pkg.length > 255 || !packagePattern.matches(pkg)) return null
            normalized += if (user == 0) pkg else "$user:$pkg"
        }
        return normalized.distinct()
    }

    private fun optionalText(values: Map<String, Any?>, key: String, limit: Int): String? {
        val value = (values[key] as? String)?.trim() ?: return null
        return value.takeIf { it.isNotEmpty() && it.length <= limit && it.none(Char::isISOControl) }
    }
}
