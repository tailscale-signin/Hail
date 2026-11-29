package com.aistra.hail.firewall.shell

import android.content.Context
import com.aistra.hail.firewall.WorkingMode
import com.aistra.hail.firewall.ui.MainActivity
import com.aistra.hail.firewall.shizuku.ShizukuShellExecutor
import com.aistra.hail.firewall.daemon.DaemonShellExecutor
import com.aistra.hail.firewall.vpn.VpnShellExecutor

object ShellExecutorProvider {
    fun forContext(context: Context): ShellExecutor {
        val prefs = context.getSharedPreferences(MainActivity.PREF_NAME, Context.MODE_PRIVATE)
        val modeName = prefs.getString(MainActivity.KEY_WORKING_MODE, WorkingMode.SHIZUKU.name)
        val executor = when (WorkingMode.fromName(modeName)) {
            WorkingMode.LADB -> DaemonShellExecutor(context)
            WorkingMode.ROOT -> RootShellExecutor()
            WorkingMode.VPN -> return VpnShellExecutor(context)
            else -> ShizukuShellExecutor()
        }
        return PerUidRoutingExecutor(context, executor)
    }
}
