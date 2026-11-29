package com.aistra.hail.firewall.firewall

object FirewallCommands {

    private const val CHAIN3 = "cmd connectivity set-chain3-enabled"
    private const val NETWORKING = "cmd connectivity set-package-networking-enabled"

    const val CHAIN3_ENABLE = "$CHAIN3 true"
    const val CHAIN3_DISABLE = "$CHAIN3 false"

    private val NETWORKING_COMMAND = Regex("$NETWORKING (true|false) (\\S+)")
    private val PACKAGE_KEY = Regex("(?:[0-9]+:)?[A-Za-z_][A-Za-z0-9_]*(?:\\.[A-Za-z_][A-Za-z0-9_]*)+")

    data class Networking(val key: String, val networkingEnabled: Boolean)

    fun networking(key: String, networkingEnabled: Boolean): String {
        require(PACKAGE_KEY.matches(key)) { "Invalid firewall package identity" }
        return "$NETWORKING $networkingEnabled $key"
    }

    fun block(key: String): String = networking(key, false)

    fun unblock(key: String): String = networking(key, true)

    fun networkingAll(keys: List<String>, networkingEnabled: Boolean): List<String> =
        keys.map { networking(it, networkingEnabled) }

    fun blockAll(keys: List<String>): List<String> = networkingAll(keys, false)

    fun unblockAll(keys: List<String>): List<String> = networkingAll(keys, true)

    fun isNetworkingCommand(command: String): Boolean = parseNetworking(command) != null

    fun isMutationCommand(command: String): Boolean = command.startsWith(NETWORKING) || command.startsWith(CHAIN3)

    fun parseNetworking(command: String): Networking? {
        val match = NETWORKING_COMMAND.matchEntire(command) ?: return null
        if (!PACKAGE_KEY.matches(match.groupValues[2])) return null
        return Networking(match.groupValues[2], match.groupValues[1].toBooleanStrict())
    }
}
