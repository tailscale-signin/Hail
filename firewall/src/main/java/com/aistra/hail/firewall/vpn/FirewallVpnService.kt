package com.aistra.hail.firewall.vpn

import android.app.Service
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.VpnService
import android.os.IBinder
import android.os.ParcelFileDescriptor
import com.aistra.hail.firewall.R
import com.aistra.hail.firewall.firewall.FirewallTargets
import com.aistra.hail.firewall.firewall.PerUidFirewall
import com.aistra.hail.firewall.ui.MainActivity
import com.aistra.hail.firewall.utils.FirewallUtils
import com.aistra.hail.firewall.utils.ManualFirewallState

class FirewallVpnService : VpnService() {

    private var tun: ParcelFileDescriptor? = null
    @Volatile private var enforcedPackages: Set<String> = emptySet()

    @Volatile
    private var network = true to true

    private val networkCallback = object : ConnectivityManager.NetworkCallback() {
        override fun onCapabilitiesChanged(net: Network, caps: NetworkCapabilities) {
            val next = caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) to
                caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)
            if (next == network) return
            network = next
            rebuild()
        }
    }

    override fun onCreate() {
        super.onCreate()
        instance = this
        if (!rebuild()) onRevoke()
        getSystemService(ConnectivityManager::class.java).registerDefaultNetworkCallback(networkCallback)
    }

    override fun onRevoke() {
        val prefs = getSharedPreferences(MainActivity.PREF_NAME, Context.MODE_PRIVATE)
        synchronized(Companion) { keys?.clear() }
        FirewallUtils.saveFirewallEnabled(this, prefs, false)
        FirewallUtils.saveActivePackages(prefs, emptySet())
        close()
        super.onRevoke()
    }

    override fun onDestroy() {
        runCatching { getSystemService(ConnectivityManager::class.java).unregisterNetworkCallback(networkCallback) }
        close()
        instance = null
        super.onDestroy()
    }

    @Synchronized
    private fun rebuild(): Boolean {
        val builder = Builder()
            .setSession(getString(R.string.hail_fw_app_name))
            .addAddress("10.215.173.1", 32)
            .addAddress("fd00:215:173::1", 128)
        val (mobile, wifi) = network
        val blocked = snapshot(this)
        val targets = FirewallTargets.vpnTargets(
            blocked, PerUidFirewall.mobileOnlyKeys(this), PerUidFirewall.wifiOnlyKeys(this), mobile, wifi
        )
        if (targets.isNotEmpty()) builder.addRoute("0.0.0.0", 0).addRoute("::", 0)
        val added = targets.ifEmpty { blocked.take(1).map { packageName } }
            .filter { runCatching { builder.addAllowedApplication(it) }.isSuccess }
        val next = if (added.isEmpty()) null else runCatching { builder.establish() }.getOrNull() ?: return false
        runCatching { tun?.close() }
        tun = next
        enforcedPackages = if (next != null) added.toSet().intersect(targets.toSet()) else emptySet()
        keepAlive(next != null)
        return true
    }

    @Synchronized
    private fun close() {
        enforcedPackages = emptySet()
        runCatching { tun?.close() }
        tun = null
        keepAlive(false)
    }

    private fun keepAlive(on: Boolean) {
        val intent = Intent(this, Keeper::class.java)
        runCatching { if (on) startService(intent) else stopService(intent) }
    }

    class Keeper : Service() {
        override fun onBind(intent: Intent?): IBinder? = null
    }

    companion object {
        @Volatile
        private var instance: FirewallVpnService? = null
        private var keys: MutableSet<String>? = null

        /** Live established tunnel membership, not saved selection or an in-flight bind request. */
        fun isCurrentlyBlocking(key: String): Boolean = instance?.enforcedPackages?.contains(key) == true

        private val connection = object : ServiceConnection {
            override fun onServiceConnected(name: ComponentName?, service: IBinder?) = Unit
            override fun onServiceDisconnected(name: ComponentName?) = Unit
        }

        fun apply(context: Context, transform: (MutableSet<String>) -> Unit): Boolean {
            val empty = synchronized(this) { state(context).apply(transform).isEmpty() }
            instance?.let { return it.rebuild() }
            if (empty) return true
            return context.applicationContext
                .bindService(Intent(context, FirewallVpnService::class.java), connection, Context.BIND_AUTO_CREATE)
        }

        private fun snapshot(context: Context): Set<String> = synchronized(this) { state(context).toSet() }

        private fun state(context: Context): MutableSet<String> = keys ?: initial(context).also { keys = it }

        private fun initial(context: Context): MutableSet<String> {
            val prefs = context.getSharedPreferences(MainActivity.PREF_NAME, Context.MODE_PRIVATE)
            // Recheck at service creation: cleanup may still leave a stale enabled
            // flag after a stop. Automatic UID ownership belongs to its own backend.
            return FirewallTargets.vpnRestoreTargets(ManualFirewallState.intent(prefs),
                FirewallUtils.loadFirewallEnabled(prefs), FirewallUtils.loadActivePackages(prefs)).toMutableSet()
        }
    }
}
