package com.aistra.hail.ui

import android.app.Instrumentation
import android.view.accessibility.AccessibilityEvent
import java.util.concurrent.TimeoutException

/** Observe the system's rendered toast events, including ones outliving a transparent Activity. */
internal fun captureResultToasts(
    instrumentation: Instrumentation,
    packageName: String,
    action: () -> Unit
): List<String> = captureResultToastTextElements(instrumentation, packageName, action)
    .map { it.joinToString("\n") }

/**
 * Retain event and text-element boundaries. Android's SystemUI toast includes the app
 * icon's accessibility label as a separate element; it is not part of the message.
 * Do not strip labels or collapse events: exact-message and duplicate checks need both.
 */
internal fun captureResultToastTextElements(
    instrumentation: Instrumentation,
    packageName: String,
    action: () -> Unit
): List<List<String>> {
    val messages = mutableListOf<List<String>>()
    var completed = false
    try {
        instrumentation.uiAutomation.executeAndWaitForEvent({
            action()
            completed = true
        }, { event ->
            if (event.eventType == AccessibilityEvent.TYPE_NOTIFICATION_STATE_CHANGED &&
                event.className?.toString() == "android.widget.Toast" &&
                event.packageName?.toString() == packageName) {
                messages += event.text.map { it.toString() }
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
