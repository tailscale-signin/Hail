package com.aistra.hail.firewall.trackers

import android.content.Context

object TrackerRegistry {
    const val PREFS_NAME = "HailFirewallTrackers"
    private val assets = listOf("trackers.json", "tracker_components.json")
    private const val MAX_ASSET_BYTES = 2 * 1024 * 1024
    internal data class Loaded(val trackers: List<Tracker>, val stamp: String, val index: TrackerSignatureIndex,
        val publisherRevision: Long? = null)
    @Volatile private var loaded: Loaded? = null

    fun trackersIfLoaded(): List<Tracker>? = loaded?.trackers
    internal fun stampIfLoaded(): String? = loaded?.stamp
    fun trackers(context: Context): List<Tracker> = database(context).trackers
    fun stamp(context: Context): String = database(context).stamp
    internal fun index(context: Context): TrackerSignatureIndex = database(context).index

    /** The scan keeps this immutable tuple for its entire lifetime, including its cache fingerprint. */
    internal fun snapshot(context: Context): Loaded = database(context)

    fun publisherRevision(context: Context): Long? = database(context).publisherRevision

    internal fun catalogChanged(context: Context) {
        synchronized(this) { loaded = null }
        TrackerRepository.invalidateCatalog()
        TrackerRuntime.onCatalogChanged(context)
    }

    private fun database(context: Context): Loaded {
        loaded?.let { return it }
        return synchronized(this) {
            loaded ?: run {
                TrackerCatalogStore.current(context)?.let { catalog ->
                    return@synchronized Loaded(catalog.trackers, catalog.stamp,
                        TrackerSignatureIndex(catalog.trackers), catalog.revision).also { loaded = it }
                }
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

    internal fun parse(json: String): List<Tracker> = TrackerCatalogData.parse(json)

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

    internal fun sha256(bytes: ByteArray): String = TrackerCatalogData.sha256(bytes)
}
