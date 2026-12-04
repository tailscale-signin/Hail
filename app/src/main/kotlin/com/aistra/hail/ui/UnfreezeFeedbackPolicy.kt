package com.aistra.hail.ui

import com.aistra.hail.app.HailApi

/** Unfreeze feedback is an informational completion overlay, never a prerequisite for launch. */
internal object UnfreezeFeedbackPolicy {
    fun shouldShow(count: Int, source: String?): Boolean =
        count > 1 && source != HailApi.WIDGET && source != HailApi.SHORTCUT
}
