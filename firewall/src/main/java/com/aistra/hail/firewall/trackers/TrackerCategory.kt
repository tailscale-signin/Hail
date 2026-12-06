package com.aistra.hail.firewall.trackers

import java.util.Locale

/** Catalog classifications describe packaged libraries, never observed network activity. */
enum class TrackerCategory(val key: String) {
    TRACKING("tracking"), ANALYTICS("analytics"), ADVERTISING("advertising"),
    PROFILING("profiling"), LOCATION("location"), CRASH_REPORTING("crash_reporting"), PUSH("push");

    companion object {
        fun fromKey(key: String): TrackerCategory? = entries.firstOrNull { it.key == key }
    }
}

fun categoriesOf(tracker: Tracker): Set<TrackerCategory> = buildSet {
    if (tracker.isTracker) add(TrackerCategory.TRACKING)
    tracker.categories.forEach { raw ->
        when (raw.lowercase(Locale.ROOT).replace('_', ' ').trim()) {
            "analytics", "analysis" -> add(TrackerCategory.ANALYTICS)
            "advertisement", "advertising", "ads" -> add(TrackerCategory.ADVERTISING)
            "profiling", "identification", "fingerprinting" -> add(TrackerCategory.PROFILING)
            "location", "location tracking" -> add(TrackerCategory.LOCATION)
            "crash reporting", "crash" -> add(TrackerCategory.CRASH_REPORTING)
            "push", "push services", "push notifications" -> add(TrackerCategory.PUSH)
            "tracking", "tracker" -> add(TrackerCategory.TRACKING)
        }
    }
}

fun categoryCounts(trackers: Collection<Tracker>): Map<TrackerCategory, Int> =
    trackers.distinctBy { it.id }.flatMap { categoriesOf(it) }.groupingBy { it }.eachCount()

data class InspectedComponent(
    val name: String,
    /** activity, service, receiver or provider. This is a declaration, not a running-state claim. */
    val type: String,
    val exported: Boolean,
    val enabled: Boolean,
    val permission: String? = null,
    val bootReceiver: Boolean = false,
)

data class InspectedPermission(val name: String, val granted: Boolean? = null)

data class PackageInspection(
    val components: List<InspectedComponent> = emptyList(),
    val permissions: List<InspectedPermission> = emptyList(),
    val complete: Boolean = true,
    val sharedUserId: String? = null,
    val uid: Int? = null,
)
