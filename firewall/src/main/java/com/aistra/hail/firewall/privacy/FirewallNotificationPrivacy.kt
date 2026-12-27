package com.aistra.hail.firewall.privacy

import android.app.NotificationManager
import android.content.Context
import android.content.SharedPreferences
import android.os.Build
import com.aistra.hail.firewall.services.AppMonitorService
import com.aistra.hail.firewall.ui.MainActivity

/** Controls only notifications posted by Hail; it never reads another app's notifications. */
object FirewallNotificationPrivacy {
    const val KEY_HIDE_APP_DETAILS = "privacy_hide_notification_details"
    const val EXTRA_DETAILS_HIDDEN = "com.aistra.hail.notification.DETAILS_HIDDEN"
    private val lock = Any()
    private var listener: SharedPreferences.OnSharedPreferenceChangeListener? = null

    private fun prefs(context: Context) =
        context.getSharedPreferences(MainActivity.PREF_NAME, Context.MODE_PRIVATE)

    fun hideAppDetails(context: Context): Boolean = prefs(context).getBoolean(KEY_HIDE_APP_DETAILS, false)

    fun initialize(context: Context) = synchronized(lock) {
        if (listener != null) return@synchronized
        val app = context.applicationContext
        listener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
            if (key == null || key == KEY_HIDE_APP_DETAILS) removeIdentifyingInstallAlerts(app)
        }.also { prefs(app).registerOnSharedPreferenceChangeListener(it) }
        removeIdentifyingInstallAlerts(app)
    }

    fun setHideAppDetails(context: Context, enabled: Boolean) = synchronized(lock) {
        initialize(context)
        prefs(context).edit().putBoolean(KEY_HIDE_APP_DETAILS, enabled).apply()
        // Do not wait for a listener callback: old identifying alerts disappear before returning.
        if (enabled) removeIdentifyingInstallAlerts(context)
    }

    /** Build and post under the same gate so a queued notification cannot race an opt-in. */
    fun <T> withCurrentPolicy(context: Context, action: (Boolean) -> T): T = synchronized(lock) {
        action(hideAppDetails(context))
    }

    private fun removeIdentifyingInstallAlerts(context: Context) = synchronized(lock) {
        if (Build.VERSION.SDK_INT < 26 || !hideAppDetails(context)) return@synchronized
        val manager = context.getSystemService(NotificationManager::class.java) ?: return@synchronized
        // This API returns only the calling app's notifications. Leave service controls and
        // already-private alerts intact, including during preference/backup restoration.
        val alerts = try { manager.activeNotifications } catch (_: RuntimeException) { return@synchronized }
        for (active in alerts) {
            if (active.notification.channelId == AppMonitorService.CHANNEL_ID_LOUD &&
                !active.notification.extras.getBoolean(EXTRA_DETAILS_HIDDEN, false)) {
                // Notification service reconnection must not crash Hail's startup or preference restore.
                runCatching { manager.cancel(active.tag, active.id) }.onFailure {
                    android.util.Log.w("HailFirewall", "Could not remove an existing installation alert")
                }
            }
        }
    }
}
