package com.aistra.hail.ui

import android.view.View
import android.widget.TextView
import androidx.core.view.isVisible
import com.aistra.hail.R

/** Inline status for actions that need follow-up outside freeze and unfreeze operations. */
fun View.showActionFeedback(message: CharSequence?) {
    val panel = findViewById<View>(R.id.action_feedback_panel) ?: return
    val report = panel.findViewById<TextView>(R.id.action_feedback_message)
    report.text = message ?: ""
    panel.isVisible = !message.isNullOrEmpty()
    panel.findViewById<View>(R.id.dismiss_action_feedback).setOnClickListener {
        report.text = ""
        panel.isVisible = false
    }
}
