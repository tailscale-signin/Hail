package com.aistra.hail.rog.power

import android.content.Context

/** Local, bounded history of Hail's ASUS requests. Nothing is uploaded automatically. */
internal object AsusModeTrace {
    private const val PREFS = "hail_asus_mode_trace"
    private const val KEY = "events"

    @Synchronized fun record(context: Context, event: String) {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val line = "${System.currentTimeMillis()} " + event.replace('\n', ' ').replace('\r', ' ').take(300)
        val lines = prefs.getString(KEY, "").orEmpty().lineSequence().filter { it.isNotBlank() }.toList()
        prefs.edit().putString(KEY, (lines + line).takeLast(40).joinToString("\n")).apply()
    }

    @Synchronized fun read(context: Context): String =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY, "").orEmpty()
            .ifBlank { "No Hail mode events recorded" }
}
