package com.aistra.hail.rog

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.os.PersistableBundle

/** Keep reports out of Android clipboard previews when the system honors the sensitive flag. */
internal fun Context.copyEvidence(label: String, text: String, success: String): String {
    return try {
        val clipboard = getSystemService(ClipboardManager::class.java) ?: return "Clipboard unavailable"
        val clip = ClipData.newPlainText(label, text)
        if (android.os.Build.VERSION.SDK_INT >= 24) {
            clip.description.extras = PersistableBundle().apply {
                putBoolean("android.content.extra.IS_SENSITIVE", true)
            }
        }
        clipboard.setPrimaryClip(clip)
        success
    } catch (_: RuntimeException) {
        "Android could not copy the report"
    }
}
