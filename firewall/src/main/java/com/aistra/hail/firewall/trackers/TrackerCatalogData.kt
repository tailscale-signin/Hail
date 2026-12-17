package com.aistra.hail.firewall.trackers

import org.json.JSONObject
import java.security.MessageDigest

/** Literal identification data. Presence is not evidence of traffic or malicious behaviour. */
data class Tracker(
    val id: Int,
    val name: String,
    val categories: List<String>,
    val website: String,
    val signatures: List<String>,
    val source: String = "Exodus Privacy",
    val isTracker: Boolean = true,
    val componentSignatures: List<String> = emptyList(),
)

/** Shared literal catalog parser, independent from Android storage and UI. */
internal object TrackerCatalogData {
    internal fun parse(json: String): List<Tracker> {
        val root = JSONObject(json)
        val defaultSource = root.optString("source_name", "Exodus Privacy")
        val entries = buildList<JSONObject> {
            val array = root.optJSONArray("trackers")
            if (array != null) {
                for (i in 0 until array.length()) array.optJSONObject(i)?.let(::add)
            } else {
                val map = root.optJSONObject("trackers") ?: return emptyList()
                for (key in map.keys()) map.optJSONObject(key)?.let(::add)
            }
        }
        return entries.mapNotNull { obj ->
            val signatures = strings(obj, "signatures").ifEmpty {
                obj.optString("code_signature").split('|').map { it.trim().trim('.') }.filter { it.length > 3 }
            }.distinct()
            val components = strings(obj, "component_signatures").distinct()
            val name = obj.optString("name").trim()
            val id = obj.optInt("exodus_id", obj.optInt("id", -1))
            if (id < 0 || name.isEmpty() || signatures.isEmpty() && components.isEmpty()) null else Tracker(
                id, name, strings(obj, "categories"), obj.optString("website"), signatures,
                obj.optString("source", defaultSource), obj.optBoolean("is_tracker", true), components,
            )
        }
    }

    private fun strings(obj: JSONObject, key: String): List<String> {
        val array = obj.optJSONArray(key) ?: return emptyList()
        return (0 until array.length()).mapNotNull { array.optString(it).takeIf(String::isNotBlank) }
    }

    internal fun sha256(bytes: ByteArray): String = MessageDigest.getInstance("SHA-256").digest(bytes)
        .joinToString("") { "%02x".format(it.toInt() and 0xff) }
}
