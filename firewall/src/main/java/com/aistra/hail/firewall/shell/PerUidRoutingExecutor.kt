package com.aistra.hail.firewall.shell

import android.content.Context
import com.aistra.hail.firewall.WorkingMode
import com.aistra.hail.firewall.firewall.PerUidFirewall
import com.aistra.hail.firewall.ui.MainActivity
import com.aistra.hail.firewall.utils.AppKey
import com.aistra.hail.firewall.utils.FirewallUtils
import com.aistra.hail.firewall.utils.MultiUserApps
import com.aistra.hail.firewall.firewall.FirewallCommands
import com.aistra.hail.firewall.firewall.FirewallTargets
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
            return PerUidFirewall.chainEnabled(context)?.let { ShellResult(0, it.toString(), "") }
                ?: ShellResult(1, "", PerUidFirewall.lastError)
        }
        if (!isFirewallCommand(trimmed)) return delegate.exec(command)
        return execBatch(listOf(command)).first()
    }

    override suspend fun execBatch(commands: List<String>): List<ShellResult> {
        if (commands.isEmpty()) return emptyList()
        if (commands.any { !isFirewallCommand(it.trim()) }) return commands.map { exec(it) }

        val requested = commands.map { parse(it.trim()) }
        val mirroring = mirroringClones()
        val uidBatchMode = true // Package shell commands silently affect every Android user.
        val activeSecondary = if (mirroring) emptySet() else activeSecondaryKeys().toSet()
        val clones = cloneIndex()

        val effective = LinkedHashMap<String, Int>()
        requested.forEach { (key, rule) ->
            derivedCloneRules(key, rule, mirroring, uidBatchMode, activeSecondary, clones)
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

    private suspend fun setChain(enabled: Boolean): ShellResult =
        if (PerUidFirewall.setChainEnabled(context, enabled)) CHAIN_FALLBACK_SUCCESS
        else ShellResult(1, "", PerUidFirewall.lastError.ifEmpty { "Firewall chain change could not be verified" })

    private fun usesShellPath(key: String, uidBatchMode: Boolean, mobileOnly: (String) -> Boolean): Boolean {
        if (uidBatchMode || AppKey.isSecondary(key) || mobileOnly(key)) return false
        return !PerUidFirewall.requiresUidPath(context, key)
    }

    private fun clonesCoveredByParent(
        effective: Map<String, Int>,
        uidBatchMode: Boolean,
        mobileOnly: (String) -> Boolean
    ): Map<String, String> {
        if (uidBatchMode) return emptyMap()
        val covered = LinkedHashMap<String, String>()
        for ((key, rule) in effective) {
            if (!AppKey.isSecondary(key)) continue
            val parentKey = AppKey.packageOf(key)
            if (effective[parentKey] == rule && !mobileOnly(parentKey) && !mobileOnly(key)) covered[key] = parentKey
        }
        return covered
    }

    private fun derivedCloneRules(
        key: String,
        rule: Int,
        mirroring: Boolean,
        uidBatchMode: Boolean,
        activeSecondary: Set<String>,
        cloneIndex: Map<String, List<String>>
    ): List<Pair<String, Int>> {
        if (AppKey.isSecondary(key)) return emptyList()
        val clones = cloneIndex[AppKey.packageOf(key)].orEmpty()
        if (clones.isEmpty()) return emptyList()
        if (mirroring) return clones.map { it to rule }
        if (uidBatchMode) return emptyList()
        return if (rule == PerUidFirewall.RULE_DEFAULT) {
            clones.filter { it in activeSecondary }.map { it to PerUidFirewall.RULE_DENY }
        } else {
            clones.filterNot { it in activeSecondary }.map { it to PerUidFirewall.RULE_DEFAULT }
        }
    }

    private suspend fun usesBatchedUidRules(): Boolean {
        val prefs = context.getSharedPreferences(MainActivity.PREF_NAME, Context.MODE_PRIVATE)
        return when (WorkingMode.fromName(prefs.getString(MainActivity.KEY_WORKING_MODE, null))) {
            WorkingMode.ROOT, WorkingMode.LADB -> true
            WorkingMode.SHIZUKU, WorkingMode.VPN -> PerUidFirewall.shizukuBatchReady()
        }
    }

    private fun mirroringClones(): Boolean = !MultiUserApps.isEnabled(context)

    private suspend fun cloneIndex(): Map<String, List<String>> =
        MultiUserApps.snapshot(context).apps
            .groupBy({ it.packageName }, { it.key })

    private suspend fun clearSecondaryRules() {
        val keys = LinkedHashSet<String>(activeSecondaryKeys())
        if (mirroringClones()) {
            val prefs = context.getSharedPreferences(MainActivity.PREF_NAME, Context.MODE_PRIVATE)
            val clones = cloneIndex()
            FirewallUtils.loadActivePackages(prefs)
                .filterNot { AppKey.isSecondary(it) }
                .forEach { keys.addAll(clones[it].orEmpty()) }
        }
        if (keys.isEmpty()) return
        PerUidFirewall.setRules(context, keys.map { it to PerUidFirewall.RULE_DEFAULT })
    }

    private fun activeSecondaryKeys(): List<String> {
        val prefs = context.getSharedPreferences(MainActivity.PREF_NAME, Context.MODE_PRIVATE)
        return FirewallUtils.loadActivePackages(prefs).filter { AppKey.isSecondary(it) }
    }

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

        fun commandFor(key: String, rule: Int): String =
            FirewallCommands.networking(key, rule == PerUidFirewall.RULE_DEFAULT)
    }
}
