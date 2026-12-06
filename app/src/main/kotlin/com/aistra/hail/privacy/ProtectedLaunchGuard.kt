package com.aistra.hail.privacy

import com.aistra.hail.HailApp.Companion.app
import com.aistra.hail.app.FreezeActionException
import com.aistra.hail.firewall.privacy.PrivacyEnforcementCoordinator
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Every launcher entry reaches this guard through AppManager, including shortcuts and widgets. */
internal object ProtectedLaunchGuard {
    suspend fun verify(packageName: String, notifyFailure: Boolean = false) {
        if (!HailPrivacySettings.mayOpenApp(app)) {
            val message = app.getString(com.aistra.hail.R.string.privacy_device_unlock_required)
            withContext(Dispatchers.Main.immediate) { com.aistra.hail.utils.HUI.showToast(message) }
            throw FreezeActionException(message)
        }
        if (android.os.Build.VERSION.SDK_INT < 30) return
        val outcome = withContext(Dispatchers.IO) {
            PrivacyEnforcementCoordinator.prepareLaunch(app, PrivacyAutomationSafety.key(app, packageName))
        }
        if (!outcome.allowed) {
            val message = outcome.message ?: "Network protection could not be verified. App was not opened."
            // Home and shortcut routes intentionally consume this exception without a dialog.
            withContext(Dispatchers.Main.immediate) { com.aistra.hail.utils.HUI.showToast(message) }
            throw FreezeActionException(message)
        }
        if (notifyFailure && outcome.required && !outcome.verified) withContext(Dispatchers.Main.immediate) {
            val reason = outcome.message?.lineSequence()?.firstOrNull()?.take(180)?.trimEnd('.')
                ?: "Network protection is unverified"
            com.aistra.hail.utils.HUI.showToast("$reason. Strict protection is off.")
        }
    }
}
