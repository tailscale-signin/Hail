package com.aistra.hail.firewall.receivers

import android.app.KeyguardManager
import android.content.Context
import android.content.SharedPreferences
import android.os.PowerManager
import com.aistra.hail.firewall.FirewallMode
import com.aistra.hail.firewall.firewall.FirewallTargets
import com.aistra.hail.firewall.ui.MainActivity

object ScreenLockModeReceiver {

    fun isDeviceLocked(context: Context): Boolean = ScreenProtectionState.shouldBlock(
        (context.getSystemService(Context.POWER_SERVICE) as? PowerManager)?.isInteractive,
        (context.getSystemService(Context.KEYGUARD_SERVICE) as? KeyguardManager)?.isDeviceLocked)

    fun lockTargets(prefs: SharedPreferences, key: String): List<String> {
        val mode = FirewallMode.fromName(prefs.getString(MainActivity.KEY_FIREWALL_MODE, FirewallMode.DEFAULT.name))
        val appModes = FirewallTargets.parseAppModes(prefs.getString(MainActivity.KEY_APP_MODES, "{}"))
        return (prefs.getStringSet(key, emptySet()) ?: emptySet())
            .map { it.trim() }
            .filter { it.isNotEmpty() && FirewallTargets.followsScreenLock(mode, appModes[it] ?: FirewallTargets.APP_MODE_INHERIT) }
    }
}

/** Screen-off protection also works when the user has no credential lock configured. */
internal object ScreenProtectionState {
    fun shouldBlock(interactive: Boolean?, deviceLocked: Boolean?): Boolean =
        interactive != true || deviceLocked != false
}
