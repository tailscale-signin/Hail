package com.aistra.hail.utils

import android.content.Context
import androidx.preference.PreferenceManager
import com.aistra.hail.firewall.privacy.DiagnosticRedactor
import java.util.UUID

object DiagnosticPrivacy {
    const val KEY = "privacy_redact_diagnostics"
    val recorder by lazy { DiagnosticRedactor(UUID.randomUUID().toString()) }
    fun enabled(context: Context): Boolean = PreferenceManager.getDefaultSharedPreferences(context).getBoolean(KEY, false)
    fun setEnabled(context: Context, enabled: Boolean) {
        PreferenceManager.getDefaultSharedPreferences(context).edit().putBoolean(KEY, enabled).apply()
    }
}
