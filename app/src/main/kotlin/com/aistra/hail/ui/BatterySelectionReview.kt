package com.aistra.hail.ui

/** Capture both sides of a mixed selection when the menu opens. Neither action toggles other apps. */
internal class BatterySelectionReview(packages: Collection<String>, marked: Set<String>) {
    private val groups = packages.distinct().partition { it in marked }
    val toRemove = groups.first
    val toAdd = groups.second
    val size get() = toRemove.size + toAdd.size
}
