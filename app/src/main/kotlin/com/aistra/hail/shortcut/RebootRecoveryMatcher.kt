package com.aistra.hail.shortcut

import android.content.pm.ApplicationInfo
import com.aistra.hail.HailApp.Companion.app
import com.aistra.hail.app.HailData
import com.aistra.hail.app.RebootSafeFreeze
import com.aistra.hail.utils.HPackages
import com.aistra.hail.utils.HShizuku

internal data class RebootRecoverySpec(
    val packageName: String,
    val messages: Set<String>,
    val button: String
)

/** Fail closed on unsupported OEM dialogs. No guessing, coordinate taps or generic OK clicks. */
internal object RebootRecoveryMatcher {
    const val ACTIVITY = "com.android.internal.app.SuspendedAppActivity"
    const val MESSAGE_ID = "android:id/message"
    const val BUTTON_ID = "android:id/button3"

    internal fun matches(spec: RebootRecoverySpec, message: String?, button: String?,
                         visible: Boolean, enabled: Boolean, clickable: Boolean): Boolean =
        visible && enabled && clickable && message != null && button != null &&
            message in spec.messages && button.trim().equals(spec.button.trim(), ignoreCase = true)

    fun prepare(pkg: String, mode: String): RebootRecoverySpec? = runCatching {
        if (!HailData.rebootSafeFreezing || !mode.startsWith(HailData.SHIZUKU) ||
            HShizuku.isAuthorized() || pkg !in RebootSafeFreeze.tracked()) return null
        val pm = app.packageManager
        val info = HPackages.getApplicationInfoOrNull(pkg, HPackages.INSTALLED_FOR_USER) ?: return null
        if (!info.enabled || HPackages.isHidden(info) ||
            info.flags and ApplicationInfo.FLAG_SUSPENDED == 0) return null
        val label = info.loadLabel(pm).toString()
        if (label.isBlank()) return null
        if (HPackages.getInstalledApplications(HPackages.INSTALLED_FOR_USER).any {
                it.packageName != pkg && it.flags and ApplicationInfo.FLAG_SUSPENDED != 0 &&
                    it.loadLabel(pm).toString() == label
            }) return null
        val system = pm.getResourcesForApplication("android")
        val messageId = system.getIdentifier("app_suspended_default_message", "string", "android")
        val buttonId = system.getIdentifier("app_suspended_unsuspend_message", "string", "android")
        if (messageId == 0 || buttonId == 0) return null
        val messages = listOf("com.android.shell", app.packageName).map { suspender ->
            val name = HPackages.getApplicationInfoOrNull(suspender)?.loadLabel(pm)?.toString() ?: suspender
            system.getString(messageId, label, name)
        }.toSet()
        val button = system.getString(buttonId)
        if (messages.any { it.isBlank() } || button.isBlank()) return null
        RebootRecoverySpec(pkg, messages, button)
    }.getOrNull()
}
