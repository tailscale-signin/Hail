package com.aistra.hail.firewall.trackers.ui

import android.content.Context
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.style.ImageSpan
import android.view.View
import android.widget.TextView
import androidx.appcompat.content.res.AppCompatResources
import androidx.core.graphics.drawable.DrawableCompat
import com.aistra.hail.firewall.R
import com.aistra.hail.firewall.trackers.TrackerCategory
import com.aistra.hail.firewall.trackers.TrackerPreferences
import com.aistra.hail.firewall.trackers.TrackerScanner.ScanResult
import com.aistra.hail.firewall.trackers.categoryCounts
import com.aistra.hail.firewall.trackers.categoriesOf

/** One interpretation of catalog matches for both app lists. Never infers live activity. */
object TrackerPresentation {
    fun categoryLabel(context: Context, category: TrackerCategory): String = context.getString(when (category) {
        TrackerCategory.TRACKING -> R.string.hail_tracker_tracking
        TrackerCategory.ANALYTICS -> R.string.hail_tracker_analytics
        TrackerCategory.ADVERTISING -> R.string.hail_tracker_advertising
        TrackerCategory.PROFILING -> R.string.hail_tracker_profiling
        TrackerCategory.LOCATION -> R.string.hail_tracker_location
        TrackerCategory.CRASH_REPORTING -> R.string.hail_tracker_crash
        TrackerCategory.PUSH -> R.string.hail_tracker_push
    })

    /** Unknown results sort below known zero. Libraries are not silently counted as trackers. */
    fun trackerCount(result: ScanResult?): Int = (result as? ScanResult.Success)?.trackers
        ?.filter { it.isTracker }?.distinctBy { it.id }?.size ?: -1

    fun sdkCount(result: ScanResult?): Int = (result as? ScanResult.Success)?.trackers
        ?.distinctBy { it.id }?.size ?: -1

    fun summary(context: Context, result: ScanResult?): String = parts(context, result).joinToString(" · ") { it.second }

    fun bind(view: TextView, context: Context, result: ScanResult?, onClick: (() -> Unit)? = null) {
        view.visibility = if (TrackerPreferences.labelsEnabled(context)) View.VISIBLE else View.GONE
        val pieces = parts(context, result)
        val text = SpannableStringBuilder()
        pieces.forEachIndexed { index, (category, label) ->
            if (index > 0) text.append(" · ")
            if (category != null) {
                val icon = AppCompatResources.getDrawable(context, icon(category))?.mutate()
                if (icon != null) {
                    DrawableCompat.setTint(icon, view.currentTextColor)
                    val size = (view.textSize * 1.1f).toInt().coerceAtLeast(1)
                    icon.setBounds(0, 0, size, size)
                    val start = text.length
                    text.append("\uFFFC ")
                    text.setSpan(ImageSpan(icon, ImageSpan.ALIGN_BASELINE), start, start + 1, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                }
            }
            text.append(label)
        }
        view.text = text
        view.contentDescription = context.getString(R.string.hail_tracker_tap_details, summary(context, result))
        view.isClickable = onClick != null
        view.isFocusable = onClick != null
        view.setOnClickListener(if (onClick == null) null else View.OnClickListener { onClick() })
    }

    private fun parts(context: Context, result: ScanResult?): List<Pair<TrackerCategory?, String>> = buildList {
        when (result) {
            null -> add(null to context.getString(R.string.hail_tracker_not_scanned))
            is ScanResult.Failed -> add(null to context.getString(R.string.hail_tracker_unavailable))
            is ScanResult.Success -> {
                val unique = result.trackers.distinctBy { it.id }
                if (unique.isEmpty()) {
                    add(null to context.getString(if (result.complete) R.string.hail_tracker_no_known else R.string.hail_tracker_partial_empty))
                } else {
                    add(null to context.resources.getQuantityString(R.plurals.hail_tracker_sdk_count, unique.size, unique.size))
                    val visible = TrackerPreferences.visibleCategories(context)
                    val counts = categoryCounts(unique)
                    TrackerCategory.entries.filter { it in visible }.forEach { category ->
                        val count = counts[category] ?: 0
                        if (count > 0) add(category to context.getString(R.string.hail_tracker_category_count, categoryLabel(context, category), count))
                    }
                    if (!result.complete) add(null to context.getString(R.string.hail_tracker_partial))
                }
            }
        }
    }

    private fun icon(category: TrackerCategory): Int = when (category) {
        TrackerCategory.TRACKING -> R.drawable.hail_tracker_ic_tracking
        TrackerCategory.ANALYTICS -> R.drawable.hail_tracker_ic_analytics
        TrackerCategory.ADVERTISING -> R.drawable.hail_tracker_ic_advertising
        TrackerCategory.PROFILING -> R.drawable.hail_tracker_ic_profiling
        TrackerCategory.LOCATION -> R.drawable.hail_tracker_ic_location
        TrackerCategory.CRASH_REPORTING -> R.drawable.hail_tracker_ic_crash
        TrackerCategory.PUSH -> R.drawable.hail_tracker_ic_push
    }
}

enum class TrackerFilter(val category: TrackerCategory? = null) {
    ALL, DETECTED, SDK_MATCHES, NO_KNOWN, INCOMPLETE, CHANGED,
    TRACKING(TrackerCategory.TRACKING), ANALYTICS(TrackerCategory.ANALYTICS),
    ADVERTISING(TrackerCategory.ADVERTISING), PROFILING(TrackerCategory.PROFILING),
    LOCATION(TrackerCategory.LOCATION), CRASH_REPORTING(TrackerCategory.CRASH_REPORTING), PUSH(TrackerCategory.PUSH);

    fun matches(result: ScanResult?): Boolean {
        val success = result as? ScanResult.Success
        return when (this) {
            ALL -> true
            DETECTED -> success?.trackers?.any { it.isTracker } == true
            SDK_MATCHES -> success?.trackers?.isNotEmpty() == true
            NO_KNOWN -> success?.complete == true && success.trackers.none { it.isTracker }
            INCOMPLETE -> success?.complete != true
            CHANGED -> success != null && (success.addedIds.isNotEmpty() || success.removedIds.isNotEmpty())
            else -> success?.trackers?.any { category in categoriesOf(it) } == true
        }
    }

    fun label(context: Context): String = category?.let { TrackerPresentation.categoryLabel(context, it) }
        ?: context.getString(when (this) {
            ALL -> R.string.hail_tracker_filter_all
            DETECTED -> R.string.hail_tracker_filter_detected
            SDK_MATCHES -> R.string.hail_tracker_filter_sdk
            NO_KNOWN -> R.string.hail_tracker_no_known
            INCOMPLETE -> R.string.hail_tracker_filter_incomplete
            CHANGED -> R.string.hail_tracker_filter_changed
            else -> R.string.hail_tracker_filter_all
        })
}
