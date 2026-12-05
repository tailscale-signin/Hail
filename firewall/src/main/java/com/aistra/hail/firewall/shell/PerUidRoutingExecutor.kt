package com.aistra.hail.firewall.shell

import android.content.Context
import com.aistra.hail.firewall.firewall.PerUidFirewall
import com.aistra.hail.firewall.utils.AppKey
import com.aistra.hail.firewall.utils.MultiUserApps
import com.aistra.hail.firewall.firewall.FirewallCommands
import kotlinx.coroutines.CancellationException
class PerUidRoutingExecutor(
    private val context: Context,
    private val delegate: ShellExecutor
) : ShellExecutor {

    override suspend fun exec(command: String): ShellResult {
        val trimmed = command.trim()
        if (trimmed == CHAIN3_DISABLE) {
            return setChain(false)
        }
        if (trimmed == FirewallCommands.CHAIN3_ENABLE) return setChain(true)
        if (trimmed == "cmd connectivity get-chain3-enabled") {
            val result = PerUidFirewall.chainEnabledResult(context)
            return result.fold(
                onSuccess = { ShellResult(0, it.toString(), "") },
                onFailure = { ShellResult(1, "", com.aistra.hail.firewall.firewall.FirewallBackendReply.detail(it)) }
            )
        }
        if (!isFirewallCommand(trimmed)) {
            if (FirewallCommands.isMutationCommand(trimmed)) return ShellResult(1, "", "Invalid firewall command; no shell fallback is allowed")
            return delegate.exec(command)
        }
        return execBatch(listOf(command)).first()
    }

    override suspend fun execBatch(commands: List<String>): List<ShellResult> {
        if (commands.isEmpty()) return emptyList()
        if (commands.any { !isFirewallCommand(it.trim()) }) return commands.map { exec(it) }

        val requested = commands.map { parse(it.trim()) }
        val mirroring = mirroringClones()
        val clones = try {
            if (mirroring) cloneIndex() else emptyMap()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            return commands.map { ShellResult(1, "", error.message ?: "Profile scan unavailable") }
        }

        val effective = LinkedHashMap<String, Int>()
        requested.forEach { (key, rule) ->
            derivedCloneRules(key, rule, mirroring, clones)
                .forEach { (cloneKey, cloneRule) -> effective.putIfAbsent(cloneKey, cloneRule) }
        }
        requested.forEach { (key, rule) -> effective[key] = rule }

        val uidRules = effective.toList()
        val uidResults = PerUidFirewall.setRules(context, uidRules)

        val resultsByKey = HashMap<String, ShellResult>(effective.size)
        uidRules.forEachIndexed { index, (key, _) ->
            resultsByKey[key] = resultFor(key, uidResults[index])
        }
        return requested.map { (key, _) ->
            // Mirrored copies are part of the operation; never hide their failures.
            val related = if (mirroring && !AppKey.isSecondary(key)) listOf(key) + clones[AppKey.packageOf(key)].orEmpty() else listOf(key)
            related.mapNotNull { resultsByKey[it] }.firstOrNull { !it.success } ?: resultsByKey.getValue(key)
        }
    }

    private suspend fun setChain(enabled: Boolean): ShellResult {
        val result = PerUidFirewall.setChainEnabledOutcome(context, enabled)
        return if (result.success) CHAIN_FALLBACK_SUCCESS
        else ShellResult(1, "", result.error.ifBlank { "Firewall chain change could not be verified" })
    }

    private fun derivedCloneRules(
        key: String,
        rule: Int,
        mirroring: Boolean,
        cloneIndex: Map<String, List<String>>
    ): List<Pair<String, Int>> {
        if (AppKey.isSecondary(key)) return emptyList()
        val clones = cloneIndex[AppKey.packageOf(key)].orEmpty()
        if (clones.isEmpty()) return emptyList()
        return if (mirroring) clones.map { it to rule } else emptyList()
    }

    private fun mirroringClones(): Boolean = !MultiUserApps.isEnabled(context)

    private suspend fun cloneIndex(): Map<String, List<String>> =
        MultiUserApps.snapshot(context, requireFresh = true).packageToCopies

    private fun resultFor(key: String, outcome: PerUidFirewall.RuleOutcome): ShellResult = when {
        outcome.success -> PER_UID_SUCCESS
        outcome.error == PerUidFirewall.UNRESOLVED_UID_ERROR -> unresolved(key)
        else -> ShellResult(exitCode = 1, stdout = "", stderr = outcome.error)
    }

    private fun unresolved(key: String) = ShellResult(
        exitCode = 1,
        stdout = "",
        stderr = "No uid known for $key; refresh the app list while the backend is connected"
    )

    private companion object {
        const val CHAIN3_DISABLE = FirewallCommands.CHAIN3_DISABLE

        val PER_UID_SUCCESS = ShellResult(exitCode = 0, stdout = "per-uid rule applied", stderr = "")
        val CHAIN_FALLBACK_SUCCESS = ShellResult(exitCode = 0, stdout = "chain set via binder", stderr = "")

        fun isFirewallCommand(trimmed: String): Boolean =
            FirewallCommands.isNetworkingCommand(trimmed)

        fun parse(trimmed: String): Pair<String, Int> {
            val parsed = FirewallCommands.parseNetworking(trimmed)!!
            val rule = if (parsed.networkingEnabled) PerUidFirewall.RULE_DEFAULT else PerUidFirewall.RULE_DENY
            return parsed.key to rule
        }

    }
}
