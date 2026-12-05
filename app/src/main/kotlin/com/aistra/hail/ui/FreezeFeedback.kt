package com.aistra.hail.ui

import android.widget.Toast
import androidx.annotation.MainThread
import com.aistra.hail.HailApp.Companion.app
import com.aistra.hail.R
import com.aistra.hail.app.FreezeResult

/** One brief completion toast for an explicit freeze request, including partial failures. */
object FreezeFeedback {
    private var toast: Toast? = null

    @MainThread
    fun show(result: FreezeResult) {
        val message = buildList {
            // Stored settings, already-frozen apps, and repairs are not newly frozen apps.
            add(app.resources.getQuantityString(
                R.plurals.apps_frozen_count, result.newlyFrozenCount, result.newlyFrozenCount))
            if (result.failed.isNotEmpty()) add(app.resources.getQuantityString(
                R.plurals.freeze_feedback_failed_count, result.failed.size, result.failed.size))
            val unavailable = (result.missing + result.notInstalled).size
            if (unavailable > 0) add(app.resources.getQuantityString(
                R.plurals.freeze_feedback_unavailable_count, unavailable, unavailable))
            if (result.firewallFailures.isNotEmpty()) add(app.getString(R.string.freeze_feedback_network_unverified))
        }.joinToString(" · ")
        showText(message)
    }

    @MainThread
    fun showFailure() = showText(app.getString(R.string.freeze_feedback_failed))

    @MainThread
    fun showSkipped() = showText(app.getString(R.string.freeze_feedback_skipped))

    @MainThread
    private fun showText(message: CharSequence) {
        toast?.cancel()
        // The application context lets shortcut feedback outlive its transparent Activity.
        toast = Toast.makeText(app, message, Toast.LENGTH_SHORT).also { it.show() }
    }
}
