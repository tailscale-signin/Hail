package com.aistra.hail.firewall.profiles

import android.content.Context
import com.aistra.hail.firewall.model.Profile
import com.aistra.hail.firewall.shell.ShellExecutorProvider
import com.aistra.hail.firewall.ui.FirewallOperations
import com.aistra.hail.firewall.ui.MainActivity
import com.aistra.hail.firewall.utils.FirewallControlTrace
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

object ProfileActivator {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    fun activateAndEnable(context: Context, profile: Profile) {
        FirewallOperations.activateProfile(context.applicationContext, profile, FirewallControlTrace.Source.WIDGET)
    }

    fun activateFromTile(context: Context, profile: Profile) {
        val appContext = context.applicationContext
        val collapseShade = appContext
            .getSharedPreferences(MainActivity.PREF_NAME, Context.MODE_PRIVATE)
            .getBoolean(MainActivity.KEY_TILE_COLLAPSE_SHADE, true)

        FirewallOperations.activateProfile(appContext, profile, FirewallControlTrace.Source.QUICK_SETTINGS)

        if (collapseShade) {
            scope.launch {
                try {
                    val result = ShellExecutorProvider.forContext(appContext).exec("cmd statusbar collapse")
                    if (!result.success) android.util.Log.w("HailFirewall", "Could not collapse Quick Settings")
                } catch (cancelled: kotlinx.coroutines.CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    android.util.Log.w("HailFirewall", "Could not collapse Quick Settings")
                }
            }
        }
    }
}
