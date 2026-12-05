package com.aistra.hail.ui

import android.app.Instrumentation
import android.view.accessibility.AccessibilityEvent
import java.util.concurrent.TimeoutException

/** Observe the system's rendered toast events, including ones outliving a transparent Activity. */
internal fun captureResultToasts(
    instrumentation: Instrumentation,
    packageName: String,
    action: () -> Unit
): List<String> {
    val messages = mutableListOf<String>()
    var completed = false
    try {
        instrumentation.uiAutomation.executeAndWaitForEvent({
            action()
            completed = true
        }, { event ->
            if (event.eventType == AccessibilityEvent.TYPE_NOTIFICATION_STATE_CHANGED &&
                event.className?.toString() == "android.widget.Toast" &&
                event.packageName?.toString() == packageName) {
                messages += event.text.joinToString("\n")
            }
            // Keep collecting after the first toast. A duplicate can be queued behind it.
            false
        }, 3_000)
        error("The toast collector must wait through its observation window")
    } catch (timeout: TimeoutException) {
        // A timeout from the action/work query is a failure, not proof of a quiet outcome.
        if (!completed) throw timeout
    }
    return messages
}
