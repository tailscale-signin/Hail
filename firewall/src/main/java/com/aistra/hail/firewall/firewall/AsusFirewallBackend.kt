package com.aistra.hail.firewall.firewall

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.PermissionInfo
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Build

/**
 * Discovers user-accessible Mobile Manager screens. A package, permission declaration,
 * or shell/root grant is never evidence of a supported OEM mutation protocol.
 */
object AsusFirewallBackend {
    const val PACKAGE = "com.asus.mobilemanager"
    const val PERMISSION = "com.asus.permission.MANAGE_FIREWALL"
    private val knownPermissions = setOf(PERMISSION, "com.asus.mobilemanager.permission.MANAGE_MGR_FIREWALL")

    /** OEM builds may expose different names. Only report known firewall permissions. */
    fun firewallPermission(servicePermissions: List<String?>): String =
        servicePermissions.filterNotNull().firstOrNull { it in knownPermissions } ?: PERMISSION

    val isAsus: Boolean get() = Build.MANUFACTURER.trim().equals("asus", ignoreCase = true)

    data class Screen(val component: ComponentName, val requiresPermission: String?)
    data class Capability(
        val installed: Boolean,
        val version: String?,
        val permissionProtection: String?,
        val permissionGranted: Boolean,
        val screens: List<Screen>,
        val launcher: Intent?,
        val interfaces: List<String> = emptyList(),
        val permissionName: String = PERMISSION
    ) {
        // No vendor protocol has been qualified for any firmware yet.
        val nativeWritesVerified: Boolean get() = false
    }

    /** Only exported, enabled activities that this app can start are eligible. */
    fun accessible(exported: Boolean, enabled: Boolean, appEnabled: Boolean, permission: String?,
        permissionGranted: (String) -> Boolean): Boolean =
        exported && enabled && appEnabled && (permission == null || permissionGranted(permission))

    fun screenPriority(name: String): Int {
        val simple = name.substringAfterLast('.').lowercase()
        return when {
            "firewall" in simple -> 0
            "datausage" in simple || "data_usage" in simple -> 1
            "network" in simple -> 2
            else -> 3
        }
    }

    @Suppress("DEPRECATION")
    fun scan(context: Context): Capability {
        if (!isAsus) return Capability(false, null, null, false, emptyList(), null)
        val pm = context.packageManager
        fun granted(permission: String) = pm.checkPermission(permission, context.packageName) == PackageManager.PERMISSION_GRANTED
        val info = try {
            pm.getPackageInfo(PACKAGE, PackageManager.GET_ACTIVITIES or PackageManager.GET_SERVICES or
                PackageManager.GET_PROVIDERS)
        } catch (_: PackageManager.NameNotFoundException) {
            null
        }
        val permission = firewallPermission(info?.services.orEmpty()
            .filter { it.name.contains("firewall", ignoreCase = true) }.map { it.permission })
        val protection = try {
            val permissionInfo = pm.getPermissionInfo(permission, 0)
            when (permissionInfo.protectionLevel and PermissionInfo.PROTECTION_MASK_BASE) {
                PermissionInfo.PROTECTION_NORMAL -> "normal"
                PermissionInfo.PROTECTION_DANGEROUS -> "dangerous"
                PermissionInfo.PROTECTION_SIGNATURE -> "signature"
                else -> "other"
            }
        } catch (_: PackageManager.NameNotFoundException) { null }
        if (info == null) return Capability(false, null, protection, granted(permission), emptyList(), null,
            permissionName = permission)
        val screens = info.activities.orEmpty().filter { activity ->
            accessible(activity.exported, activity.enabled, activity.applicationInfo.enabled,
                activity.permission, ::granted) && screenPriority(activity.name) < 3
        }.sortedWith(compareBy({ screenPriority(it.name) }, { it.name }))
            .map { Screen(ComponentName(PACKAGE, it.name), it.permission) }
        val launcher = pm.getLaunchIntentForPackage(PACKAGE)
        // Export and permission metadata are discovery evidence only. Never call an unknown Binder.
        val interfaces = buildList {
            info.services.orEmpty().filter { it.exported && it.enabled }.forEach {
                add("service ${it.name} permission=${it.permission ?: "none"}")
            }
            info.providers.orEmpty().filter { it.exported && it.enabled }.forEach {
                add("provider ${it.authority} read=${it.readPermission ?: "none"} write=${it.writePermission ?: "none"}")
            }
        }.filter { it.contains("firewall", true) || it.contains("network", true) ||
            it.contains("data", true) || it.contains("traffic", true) }.take(40)
        return Capability(true, info.versionName, protection, granted(permission), screens, launcher, interfaces, permission)
    }

    /** Recheck the component when opening, since an OEM update may have replaced it. */
    fun open(context: Context): Boolean {
        val capability = scan(context)
        val intent = capability.screens.firstOrNull()?.let { Intent().setComponent(it.component) }
            ?: capability.launcher ?: return false
        return try {
            context.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            true
        } catch (_: RuntimeException) { false }
    }

    /** Open the selected app's system network page where supported, with App info as fallback. */
    fun openAppNetwork(context: Context, packageName: String): Boolean {
        if (!packageName.matches(Regex("[A-Za-z][A-Za-z0-9_]*(\\.[A-Za-z][A-Za-z0-9_]*)+"))) return false
        val uri = android.net.Uri.fromParts("package", packageName, null)
        val intents = listOf(
            Intent("android.settings.APP_DATA_USAGE_SETTINGS").setData(uri),
            Intent(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS).setData(uri)
        )
        return intents.any {
            try {
                context.startActivity(it.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                true
            } catch (_: RuntimeException) { false }
        }
    }

    data class NetworkObservation(val transports: Set<String>, val ipv4: Boolean, val ipv6: Boolean)
    fun network(context: Context): NetworkObservation {
        val cm = context.getSystemService(ConnectivityManager::class.java)
            ?: return NetworkObservation(emptySet(), false, false)
        return try {
            val active = cm.activeNetwork
            val caps = active?.let { cm.getNetworkCapabilities(it) }
            val transports = buildSet {
                if (caps?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true) add("Wi-Fi")
                if (caps?.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) == true) add("Cellular")
                if (caps?.hasTransport(NetworkCapabilities.TRANSPORT_VPN) == true) add("VPN")
                if (caps?.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) == true) add("Ethernet")
            }
            val addresses = active?.let { cm.getLinkProperties(it) }?.linkAddresses.orEmpty()
            NetworkObservation(transports, addresses.any { it.address is java.net.Inet4Address },
                addresses.any { it.address is java.net.Inet6Address })
        } catch (_: SecurityException) { NetworkObservation(emptySet(), false, false) }
    }
}

