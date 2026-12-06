package com.aistra.hail.firewall.trackers

import android.content.Context
import com.aistra.hail.firewall.utils.AppKey
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

/** Device-local choices shared by the Apps and Firewall surfaces. No scan data leaves the device. */
object TrackerPreferences {
    const val PREF_NAME = "HailTrackerPreferences"
    private const val LABELS = "labels"
    private const val AUTOMATIC_SCAN = "automatic_scan"
    private const val CATEGORIES = "visible_categories"
    private const val AUTO_FIREWALL = "automatic_firewall"
    private const val AUTO_CATEGORIES = "automatic_firewall_categories"
    private const val EXCLUDED = "automatic_firewall_exclusions"
    internal const val ENABLED_SINCE = "automatic_firewall_enabled_since"

    private val revision = MutableStateFlow(0L)
    val changes = revision.asStateFlow()
    private fun prefs(context: Context) = context.applicationContext.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
    private fun changed() { revision.update { it + 1 } }

    fun labelsEnabled(context: Context): Boolean = prefs(context).getBoolean(LABELS, true)
    fun setLabelsEnabled(context: Context, enabled: Boolean) {
        if (labelsEnabled(context) == enabled) return
        prefs(context).edit().putBoolean(LABELS, enabled).apply()
        changed()
    }

    fun automaticScanning(context: Context): Boolean = prefs(context).getBoolean(AUTOMATIC_SCAN, true)
    fun setAutomaticScanning(context: Context, enabled: Boolean) {
        if (automaticScanning(context) == enabled) return
        prefs(context).edit().putBoolean(AUTOMATIC_SCAN, enabled).apply()
        changed()
        if (enabled) TrackerRuntime.onForeground(context, force = true) else TrackerRuntime.cancel(context)
    }

    fun visibleCategories(context: Context): Set<TrackerCategory> = readCategories(context, CATEGORIES, TrackerCategory.entries.toSet())
    fun setVisibleCategories(context: Context, categories: Set<TrackerCategory>) {
        if (visibleCategories(context) == categories) return
        prefs(context).edit().putStringSet(CATEGORIES, categories.mapTo(linkedSetOf()) { it.key }).apply()
        changed()
    }

    fun autoFirewallEnabled(context: Context): Boolean = prefs(context).getBoolean(AUTO_FIREWALL, false)
    fun setAutoFirewallEnabled(context: Context, enabled: Boolean) {
        if (autoFirewallEnabled(context) == enabled) return
        val preferences = prefs(context)
        val newlyEnabled = enabled && !autoFirewallEnabled(context)
        preferences.edit().putBoolean(AUTO_FIREWALL, enabled).apply {
            if (newlyEnabled) putLong(ENABLED_SINCE, System.currentTimeMillis())
        }.apply()
        changed()
        if (newlyEnabled) TrackerRuntime.onForeground(context, force = true)
    }

    fun autoFirewallCategories(context: Context): Set<TrackerCategory> =
        readCategories(context, AUTO_CATEGORIES, setOf(TrackerCategory.TRACKING))

    fun setAutoFirewallCategories(context: Context, categories: Set<TrackerCategory>) {
        if (autoFirewallCategories(context) == categories) return
        prefs(context).edit().putStringSet(AUTO_CATEGORIES, categories.mapTo(linkedSetOf()) { it.key }).apply()
        changed()
    }

    private fun readCategories(context: Context, key: String, defaults: Set<TrackerCategory>): Set<TrackerCategory> =
        prefs(context).getStringSet(key, null)?.mapNotNullTo(linkedSetOf(), TrackerCategory::fromKey) ?: defaults

    fun excludedKeys(context: Context): Set<String> = prefs(context).getStringSet(EXCLUDED, emptySet()).orEmpty().toSet()

    @Synchronized fun setExcludedKeys(context: Context, keys: Set<String>) {
        val normalized = keys.mapTo(linkedSetOf(), AppKey::normalize)
        if (excludedKeys(context) == normalized) return
        prefs(context).edit().putStringSet(EXCLUDED, normalized).apply()
        changed()
    }

    fun isExcluded(context: Context, packageName: String, userId: Int): Boolean =
        AppKey.of(userId, packageName) in excludedKeys(context)

    @Synchronized fun setExcluded(context: Context, packageName: String, userId: Int, excluded: Boolean) {
        val keys = excludedKeys(context).toMutableSet()
        val key = AppKey.of(userId, packageName)
        if (excluded) keys.add(key) else keys.remove(key)
        setExcludedKeys(context, keys)
    }

    internal fun enabledSince(context: Context): Long = prefs(context).getLong(ENABLED_SINCE, Long.MAX_VALUE)
}
