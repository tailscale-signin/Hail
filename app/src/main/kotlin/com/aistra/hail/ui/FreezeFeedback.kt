package com.aistra.hail.ui

import android.widget.Toast
import androidx.annotation.MainThread
import com.aistra.hail.HailApp.Companion.app
import com.aistra.hail.R
import com.aistra.hail.app.FreezeResult

/** One count-only completion toast for an explicit freeze request; details remain in diagnostics. */
object FreezeFeedback {
    private var toast: Toast? = null

    @MainThread
    fun show(result: FreezeResult) = showCount(result.newlyFrozenCount)

    // No confirmed new freezes are available for a failed or skipped request.
    @MainThread
    fun showFailure() = showCount(0)

    @MainThread
    fun showSkipped() = showCount(0)

    @MainThread
    private fun showCount(count: Int) = showText(app.resources.getQuantityString(
        R.plurals.apps_frozen_count, count, count))

    @MainThread
    private fun showText(message: CharSequence) {
        toast?.cancel()
        // The application context lets shortcut feedback outlive its transparent Activity.
        toast = Toast.makeText(app, message, Toast.LENGTH_SHORT).also { it.show() }
    }
}
