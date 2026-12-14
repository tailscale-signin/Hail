package com.aistra.hail.firewall.firewall

import android.content.Context
import com.aistra.hail.firewall.R
import com.aistra.hail.firewall.utils.MultiUserApps

/** Local is one indivisible scope: LAN, IP loopback and local IP discovery, on both IP families. */
enum class NetworkScope { WIFI, MOBILE, LOCAL, VPN }

/**
 * A saved whole-UID policy must never be presented as four independently enforced rules.
 * All current transports, including Root, use the same Android UID-policy engine. A root
 * grant alone does not install an interface/destination/loopback filtering engine.
 */
object NetworkControls {
    data class Capabilities(
        val supportsAllCoveredNetworks: Boolean,
        val supportsMeteredNetworks: Boolean,
        val independentScopes: Set<NetworkScope> = emptySet(),
        val independentLocalIncludesLoopback: Boolean = false
    )

    /** Root is a transport, not evidence of a separately implemented packet-filter backend. */
    fun capabilities(context: Context): Capabilities = Capabilities(
        supportsAllCoveredNetworks = android.os.Build.VERSION.SDK_INT >= 33,
        supportsMeteredNetworks = PerUidFirewall.supportsMobileOnly(context))
    data class Control(
        val scope: NetworkScope,
        val blocked: Boolean,
        val available: Boolean,
        val metered: Boolean = false,
        val reason: String? = null
    )

    /** Reads saved scope only; opening a row never probes a privileged service or applies rules. */
    fun snapshot(context: Context, key: String): List<Control> {
        val meteredOnly = FirewallTargets.isMobileOnly(PerUidFirewall.mobileOnlyKeys(context), key,
            MultiUserApps.isEnabled(context))
        return NetworkScope.entries.map { scope ->
            Control(scope = scope,
                // This describes the selected scope, never a fresh enforcement observation.
                blocked = NetworkControlPolicy.coveredByUidPolicy(scope, meteredOnly),
                available = scope in capabilities(context).independentScopes,
                metered = scope == NetworkScope.MOBILE && meteredOnly,
                reason = context.getString(when (scope) {
                    NetworkScope.WIFI -> R.string.hail_fw_network_wifi_unavailable
                    NetworkScope.MOBILE -> R.string.hail_fw_network_mobile_unavailable
                    NetworkScope.LOCAL -> R.string.hail_fw_network_local_unavailable
                    NetworkScope.VPN -> R.string.hail_fw_network_vpn_unavailable
                }))
        }
    }

    /** Reject unsupported writes at the API boundary as well as disabling their UI controls. */
    @Suppress("UNUSED_PARAMETER")
    suspend fun setBlocked(context: Context, keys: Collection<String>, scope: NetworkScope,
                           blocked: Boolean): Result<Unit> = Result.failure(UnsupportedOperationException(
        snapshot(context, keys.firstOrNull().orEmpty()).first { it.scope == scope }.reason))
}

internal object NetworkControlPolicy {
    /** Expand only when an engine implements and verifies the complete requested scope. */
    @Suppress("UNUSED_PARAMETER")
    fun canSetIndependently(scope: NetworkScope): Boolean = false

    fun coveredByUidPolicy(scope: NetworkScope, meteredOnly: Boolean): Boolean = when (scope) {
        // All-network policy covers ordinary app network traffic. The combined Local scope
        // also promises loopback; UID-policy readback cannot establish that promise.
        NetworkScope.LOCAL -> false
        NetworkScope.MOBILE -> true
        NetworkScope.WIFI, NetworkScope.VPN -> !meteredOnly
    }
}
