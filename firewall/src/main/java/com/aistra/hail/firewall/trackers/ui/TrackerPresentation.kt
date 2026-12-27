package com.aistra.hail.firewall.trackers.ui

import android.content.Context
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.style.ForegroundColorSpan
import android.text.style.ImageSpan
import android.view.View
import android.widget.TextView
import androidx.appcompat.content.res.AppCompatResources
import androidx.core.content.ContextCompat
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

    /** Cards show only small color-coded category icons and distinct SDK counts.
     * Keep the full localized summary for assistive technology and the detail dialog. */
    fun bind(view: TextView, context: Context, result: ScanResult?, onClick: (() -> Unit)? = null) =
        bindInternal(view, context, result, false, onClick)

    /** Apps-only compact row: no placeholder or non-tracker SDK badges. Unknown is not a clean scan. */
    fun bindDetected(view: TextView, context: Context, result: ScanResult?, onClick: (() -> Unit)? = null) {
        val success = result as? ScanResult.Success
        val detected = success?.trackers?.filter { it.isTracker }.orEmpty()
        val visible = TrackerPreferences.visibleCategories(context)
        if (!TrackerPreferences.labelsEnabled(context) || detected.none { tracker ->
                categoriesOf(tracker).any { it in visible }
            }) {
            hideLabels(view)
            return
        }
        bindInternal(view, context, requireNotNull(success).copy(trackers = detected), true, onClick)
    }

    private fun hideLabels(view: TextView) {
        view.text = ""
        view.contentDescription = null
        view.setOnClickListener(null)
        view.isClickable = false
        view.isFocusable = false
        view.visibility = View.GONE
    }

    private fun bindInternal(view: TextView, context: Context, result: ScanResult?,
                             compactDetected: Boolean, onClick: (() -> Unit)?) {
        if (!TrackerPreferences.labelsEnabled(context)) {
            hideLabels(view)
            return
        }
        view.visibility = View.VISIBLE
        val text = SpannableStringBuilder()
        fun appendBadge(iconId: Int, color: Int, count: String? = null) {
            if (text.isNotEmpty()) text.append(if (compactDetected) " " else "   ")
            val start = text.length
            val drawable = AppCompatResources.getDrawable(context, iconId)?.mutate()
            if (drawable != null) {
                DrawableCompat.setTint(drawable, color)
                val size = (view.textSize * 1.15f).toInt().coerceAtLeast(1)
                drawable.setBounds(0, 0, size, size)
                text.append("\uFFFC")
                text.setSpan(ImageSpan(drawable, ImageSpan.ALIGN_BASELINE), start, start + 1,
                    Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            }
            if (count != null) {
                if (drawable != null) text.append("\u00A0")
                val countStart = text.length
                text.append(count)
                text.setSpan(ForegroundColorSpan(color), countStart, text.length,
                    Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            }
        }
        val neutral = view.currentTextColor
        val warning = ContextCompat.getColor(context, R.color.hail_tracker_badge_warning)
        when (result) {
            null -> appendBadge(R.drawable.hail_fw_info_24px, neutral, "—")
            is ScanResult.Failed -> appendBadge(R.drawable.hail_fw_ic_picon_warning, warning, "—")
            is ScanResult.Success -> {
                val counts = categoryCounts(result.trackers)
                val visible = TrackerPreferences.visibleCategories(context)
                TrackerCategory.entries.filter { it in visible }.forEach { category ->
                    val count = counts[category] ?: 0
                    if (count > 0) appendBadge(icon(category), ContextCompat.getColor(context,
                        badgeColor(category)), count.toString())
                }
                if (text.isEmpty()) {
                    when {
                        !result.complete -> appendBadge(R.drawable.hail_fw_ic_picon_warning, warning, "—")
                        result.trackers.isEmpty() -> appendBadge(R.drawable.hail_tracker_ic_tracking, neutral, "0")
                        else -> appendBadge(R.drawable.hail_fw_info_24px, neutral, "—")
                    }
                } else if (!result.complete && !compactDetected) {
                    // A warning icon distinguishes partial evidence from a complete scan.
                    appendBadge(R.drawable.hail_fw_ic_picon_warning, warning)
                }
            }
        }
        view.text = text
        val description = summary(context, result)
        view.contentDescription = if (onClick == null) description
            else context.getString(R.string.hail_tracker_tap_details, description)
        view.setOnClickListener(if (onClick == null) null else View.OnClickListener { onClick() })
        view.isClickable = onClick != null
        view.isFocusable = onClick != null
        if (onClick != null) view.minHeight = (48 * view.resources.displayMetrics.density).toInt()
    }

    private fun badgeColor(category: TrackerCategory): Int = when (category) {
        TrackerCategory.TRACKING -> R.color.hail_tracker_badge_tracking
        TrackerCategory.ANALYTICS -> R.color.hail_tracker_badge_analytics
        TrackerCategory.ADVERTISING -> R.color.hail_tracker_badge_advertising
        TrackerCategory.PROFILING -> R.color.hail_tracker_badge_profiling
        TrackerCategory.LOCATION -> R.color.hail_tracker_badge_location
        TrackerCategory.CRASH_REPORTING -> R.color.hail_tracker_badge_crash
        TrackerCategory.PUSH -> R.color.hail_tracker_badge_push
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
