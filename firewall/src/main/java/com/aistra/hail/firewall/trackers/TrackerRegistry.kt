package com.aistra.hail.firewall.trackers

import android.content.Context
import org.json.JSONObject
import java.security.MessageDigest

/** Literal bundled identification data. Presence is not evidence of traffic or malicious behaviour. */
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

object TrackerRegistry {
    const val PREFS_NAME = "HailFirewallTrackers"
    private val assets = listOf("trackers.json", "tracker_components.json")
    private const val MAX_ASSET_BYTES = 2 * 1024 * 1024
    private data class Loaded(val trackers: List<Tracker>, val stamp: String, val index: TrackerSignatureIndex)
    @Volatile private var loaded: Loaded? = null

    fun trackersIfLoaded(): List<Tracker>? = loaded?.trackers
    fun trackers(context: Context): List<Tracker> = database(context).trackers
    fun stamp(context: Context): String = database(context).stamp
    internal fun index(context: Context): TrackerSignatureIndex = database(context).index

    private fun database(context: Context): Loaded {
        loaded?.let { return it }
        return synchronized(this) {
            loaded ?: run {
                val texts = assets.map { name ->
                    context.assets.open(name).use { input ->
                        val bytes = input.readBytesBounded(MAX_ASSET_BYTES)
                        requireNotNull(bytes) { "Tracker catalog exceeds its size limit" }.toString(Charsets.UTF_8)
                    }
                }
                val merged = merge(parse(texts[0]), parse(texts[1]))
                require(merged.isNotEmpty()) { "Tracker catalog is empty" }
                val stamp = sha256(texts.joinToString("\u0000").toByteArray(Charsets.UTF_8))
                Loaded(merged, stamp, TrackerSignatureIndex(merged)).also { loaded = it }
            }
        }
    }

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

    internal fun merge(primary: List<Tracker>, supplement: List<Tracker>): List<Tracker> {
        val result = primary.associateByTo(linkedMapOf()) { it.id }
        supplement.forEach { extra ->
            val existing = result[extra.id]
            result[extra.id] = if (existing == null) extra else existing.copy(
                categories = (existing.categories + extra.categories).distinct(),
                signatures = (existing.signatures + extra.signatures).distinct(),
                componentSignatures = (existing.componentSignatures + extra.componentSignatures).distinct(),
                source = "${existing.source}; ${extra.source}",
                isTracker = existing.isTracker || extra.isTracker,
            )
        }
        return result.values.sortedBy { it.id }
    }

    private fun strings(obj: JSONObject, key: String): List<String> {
        val array = obj.optJSONArray(key) ?: return emptyList()
        return (0 until array.length()).mapNotNull { array.optString(it).takeIf(String::isNotBlank) }
    }

    internal fun sha256(bytes: ByteArray): String = MessageDigest.getInstance("SHA-256").digest(bytes)
        .joinToString("") { "%02x".format(it.toInt() and 0xff) }
}
