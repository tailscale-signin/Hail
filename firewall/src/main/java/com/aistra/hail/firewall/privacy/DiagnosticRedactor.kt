package com.aistra.hail.firewall.privacy

import org.json.JSONArray
import org.json.JSONObject
import java.security.MessageDigest
import com.aistra.hail.firewall.utils.FirewallControlTrace
import com.aistra.hail.firewall.utils.FirewallFailureCategories

/** Keep bounded structural evidence; free text is removed and identifiers use per-export pseudonyms. */
class DiagnosticRedactor(private val salt: String) {
    private val packages = Regex("(?<![A-Za-z0-9_])(?:[A-Za-z_][A-Za-z0-9_]*\\.)+[A-Za-z_][A-Za-z0-9_]*(?![A-Za-z0-9_])")
    private val timestamps = Regex("\\d{4}-\\d{2}-\\d{2}[T ][0-9:.]+(?:Z|[+-][0-9:]+)?")
    private val privateFields = setOf("time", "exportedutc", "timestamp", "androiduser", "userid", "uid", "appuid",
        "firstinstalltime", "lastupdatetime", "label", "applabel", "appname", "manufacturer", "model")
    private val structuralFields = setOf("source", "action", "mode", "workingmodeatexport", "step", "status",
        "backend", "protection", "state", "result", "version", "android", "managerversionname")
    private val structuralValue = Regex("[A-Za-z0-9_:+.\\-]{1,96}")
    private val operationIds = setOf("session", "operation", "batch", "request")
    private val pseudonyms = Regex("(?<![A-Za-z0-9_])(?:app|id)_[0-9a-f]{16}(?![A-Za-z0-9_])")
    fun redactLine(line: String): String = try { redact(JSONObject(line)).toString() }
        catch (_: Exception) { JSONObject().put("privacyRedacted", true).put("unparseableRecord", true).toString() }
    fun redact(value: JSONObject): JSONObject = JSONObject().apply {
        value.keys().forEach { key ->
            if (key.lowercase() !in privateFields && !key.endsWith("Utc", ignoreCase = true)) put(scrub(key), clean(value.get(key), key))
        }
        put("privacyRedacted", true)
    }
    private fun clean(value: Any?, key: String): Any? = when (value) {
        is JSONObject -> redact(value)
        is JSONArray -> JSONArray().apply { for (i in 0 until value.length()) put(clean(value.get(i), key)) }
        is String -> when {
            key.lowercase() in operationIds -> pseudonym(value, "id")
            key.endsWith("categories", ignoreCase = true) && value in FirewallFailureCategories.sanitize(setOf(value)) -> value
            key == "nextStep" && FirewallControlTrace.NextStep.entries.any { it.name == value } -> value
            key == "scope" && value in setOf("APP", "OPERATION", "SAVED_SETTLED_DENY_UID_RULES", "HELPER_TRANSACTION_ONLY") -> value
            key == "restartCounterScope" && value == "CURRENT_PROCESS_START_ATTEMPTS_AFTER_FIRST" -> value
            key == "counterScope" && value == "CURRENT_PROCESS" -> value
            key == "visibilityScope" && value == "FOCUSED_TASK_ONLY" -> value
            key == "managerVersionSource" && value in setOf("INSTALLED_PACKAGE_METADATA", "UNAVAILABLE") -> value
            key == "lastStartReason" && value in setOf("START_REQUEST", "OBSERVE_EVENTS", "STALE_SUBSCRIPTION", "MODE_CHANGED", "DISCONNECTED") -> value
            key == "registrationPhase" && value in setOf("IDLE", "STARTING", "ACTIVE", "RETIRING", "RETIREMENT_FAILED") -> value
            key == "evidenceScope" && value == "SAVED_STATE_WITH_CURRENT_BOOT_READBACK_MARKERS" -> value
            key == "scopeNames" && value in setOf("ALL_COVERED_NETWORKS", "METERED_NETWORKS") -> value
            key == "countUnits" && value == "PACKAGE_OWNER_KEYS_UIDS_AND_CHAIN_RULES_ARE_DISTINCT" -> value
            key == "typedExclusions" && value in setOf("PROTECTED_UID", "CAPABILITY_UNAVAILABLE", "APP_NOT_INSTALLED",
                "IDENTITY_UNAVAILABLE", "RULE_CONFLICT", "TRANSIENT_FAILURE", "CLEANUP_PENDING", "UNKNOWN") -> value
            packages.matches(value) || pseudonyms.matches(value) -> scrub(value)
            key.lowercase() in structuralFields && structuralValue.matches(value) -> scrub(value)
            key == "format" && value == "Hail decision log" -> value
            key in setOf("0", "1", "2", "3", "4") && value in setOf("DEFAULT", "ENABLED", "DISABLED", "DISABLED_USER", "DISABLED_UNTIL_USED") -> value
            value.isEmpty() -> value
            else -> "[text removed]"
        }
        else -> value
    }
    private fun scrub(value: String): String {
        val existing = pseudonyms.replace(value) { pseudonym(it.value, it.value.substringBefore('_')) }
        return packages.replace(timestamps.replace(existing, "[time removed]")) { pseudonym(it.value, "app") }
    }
    private fun pseudonym(value: String, prefix: String): String {
        val bytes = MessageDigest.getInstance("SHA-256").digest((salt + "\u0000" + value).toByteArray(Charsets.UTF_8))
        return prefix + "_" + bytes.take(8).joinToString("") { byte -> "%02x".format(byte.toInt() and 255) }
    }
}
