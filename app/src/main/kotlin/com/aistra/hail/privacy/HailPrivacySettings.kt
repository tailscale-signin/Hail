package com.aistra.hail.privacy

import android.app.ActivityManager
import android.app.KeyguardManager
import android.content.Context
import androidx.preference.PreferenceManager

/** Settings that apply only to Hail's own tasks and app-launch requests. */
object HailPrivacySettings {
    const val REQUIRE_DEVICE_UNLOCK = "privacy_require_device_unlock"
    const val HIDE_FROM_RECENTS = "privacy_hide_from_recents"

    private fun prefs(context: Context) = PreferenceManager.getDefaultSharedPreferences(context)

    fun requireDeviceUnlock(context: Context): Boolean = prefs(context).getBoolean(REQUIRE_DEVICE_UNLOCK, false)

    fun setRequireDeviceUnlock(context: Context, enabled: Boolean) {
        prefs(context).edit().putBoolean(REQUIRE_DEVICE_UNLOCK, enabled).apply()
    }

    fun hideFromRecents(context: Context): Boolean = prefs(context).getBoolean(HIDE_FROM_RECENTS, false)

    fun setHideFromRecents(context: Context, enabled: Boolean) {
        prefs(context).edit().putBoolean(HIDE_FROM_RECENTS, enabled).apply()
        applyRecentsPrivacy(context)
    }

    internal fun mayOpenApp(context: Context): Boolean {
        val requireUnlocked = requireDeviceUnlock(context)
        if (!requireUnlocked) return true
        val locked = try {
            (context.getSystemService(Context.KEYGUARD_SERVICE) as? KeyguardManager)?.let {
                it.isDeviceLocked || it.isKeyguardLocked
            }
        } catch (_: RuntimeException) { null }
        return HailPrivacyPolicy.mayLaunch(requireUnlocked, locked)
    }

    /** Android returns only this app's tasks. No task is opened, finished, or removed. */
    fun applyRecentsPrivacy(context: Context) {
        val exclude = hideFromRecents(context)
        val tasks = try {
            (context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager)?.appTasks.orEmpty()
        } catch (_: RuntimeException) { return }
        for (task in tasks) {
            try {
                val root = task.taskInfo?.baseIntent?.component ?: continue
                if (HailPrivacyPolicy.managesRecentsTask(root.packageName, root.className, context.packageName)) {
                    task.setExcludeFromRecents(exclude)
                }
            } catch (_: RuntimeException) {
                // A task can disappear while Android services this request; the next resume retries it.
            }
        }
    }
}
