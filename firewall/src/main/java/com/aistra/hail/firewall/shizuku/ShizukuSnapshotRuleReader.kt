package com.aistra.hail.firewall.shizuku

import android.content.pm.PackageManager
import android.os.Build
import android.os.IBinder
import com.aistra.hail.firewall.daemon.SystemDaemon
import org.lsposed.hiddenapibypass.HiddenApiBypass
import rikka.shizuku.Shizuku
import rikka.shizuku.ShizukuBinderWrapper
import rikka.shizuku.SystemServiceHelper

/**
 * Snapshot-only rule reader using the already authorized Shizuku server.
 * Do not expose mutation methods or apply the app-only mutation UID guard here:
 * a complete foreign-rule inventory must include system UIDs too.
 */
class ShizukuSnapshotRuleReader(private val server: IBinder = checkNotNull(Shizuku.getBinder())) :
    SystemDaemon.SnapshotRuleReader {

    internal fun checkAuthorization() {
        check(Shizuku.getBinder() == server && server.pingBinder() &&
            Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED) {
            "Shizuku snapshot authorization or server identity changed"
        }
    }

    private val connectivity: Any by lazy {
        checkAuthorization()
        val binder = checkNotNull(SystemServiceHelper.getSystemService("connectivity"))
        check(binder.pingBinder()) { "Connectivity binder unavailable" }
        checkNotNull(HiddenApiBypass.invoke(Class.forName("android.net.IConnectivityManager\$Stub"),
            null, "asInterface", ShizukuBinderWrapper(binder)))
    }

    override fun read(chain: Int, uid: Int): Int {
        require(Build.VERSION.SDK_INT >= 35 && uid >= 0 && (chain == 9 || chain == 12)) {
            "Unsupported snapshot readback"
        }
        checkAuthorization()
        if (Thread.currentThread().isInterrupted) throw InterruptedException()
        val proxy = connectivity
        val result = (HiddenApiBypass.invoke(proxy.javaClass, proxy,
            "getUidFirewallRule", chain, uid) as Number).toInt()
        checkAuthorization()
        return when (result) {
            0, 1 -> 0
            2 -> 2
            else -> error("Unexpected firewall rule readback")
        }
    }
}
