package com.aistra.hail.firewall.firewall

/** Native configuration remains owned by Mobile Manager until a write protocol is qualified. */
internal object HybridFirewallPolicy {
    enum class Route { ASSISTED, UNSUPPORTED }

    fun route(scope: NetworkScope, nativeUi: Boolean): Route =
        if (nativeUi && scope in setOf(NetworkScope.WIFI, NetworkScope.MOBILE)) Route.ASSISTED
        else Route.UNSUPPORTED
}
