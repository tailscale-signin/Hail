package com.aistra.hail.ui

import android.content.Context
import android.os.Build
import android.provider.Settings
import android.view.View
import android.view.animation.DecelerateInterpolator
import android.widget.TextView
import androidx.core.view.isVisible
import com.aistra.hail.R

/** Android 6 and 7 expose the system motion scale before the animator API was added. */
internal fun Context.motionEnabled(): Boolean = if (Build.VERSION.SDK_INT >= 26) {
    android.animation.ValueAnimator.areAnimatorsEnabled()
} else {
    try {
        Settings.Global.getFloat(contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f) > 0f
    } catch (_: SecurityException) {
        false
    }
}

/** Only transient panels use this effect. Authentication and private content hide immediately. */
internal fun View.reveal(show: Boolean) {
    animate().cancel()
    if (!isLaidOut && !show || !isAttachedToWindow ||
        !context.motionEnabled()) {
        alpha = 1f
        translationY = 0f
        isVisible = show
        return
    }
    if (!isVisible) {
        if (!show) return
        alpha = 0f
        translationY = -6f * resources.displayMetrics.density
        isVisible = true
    }
    animate().alpha(if (show) 1f else 0f).translationY(0f)
        .setDuration(if (show) 180 else 110)
        .setInterpolator(DecelerateInterpolator())
        .withEndAction {
            isVisible = show
            alpha = 1f
        }.start()
}

/** A pager shares one report with its parent, independent of the currently attached pages. */
fun View.showActionFeedback(message: CharSequence?) {
    val host = findViewById<View>(R.id.action_feedback_panel)
        ?: generateSequence(parent as? View) { it.parent as? View }
            .firstOrNull { it.id == R.id.home_content }?.findViewById(R.id.action_feedback_panel)
        ?: return
    val report = host.findViewById<TextView>(R.id.action_feedback_message)
    if (!message.isNullOrEmpty()) {
        report.text = message
        host.findViewById<View>(R.id.feedback_scroll).scrollTo(0, 0)
    }
    host.reveal(!message.isNullOrEmpty())
    host.findViewById<View>(R.id.dismiss_action_feedback).setOnClickListener { host.reveal(false) }
}
