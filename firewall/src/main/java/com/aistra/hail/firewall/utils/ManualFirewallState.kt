package com.aistra.hail.firewall.utils

import android.content.Context
import android.content.SharedPreferences
import android.provider.Settings
import com.aistra.hail.firewall.WorkingMode
import com.aistra.hail.firewall.FirewallMode
import com.aistra.hail.firewall.firewall.FirewallTargets
import com.aistra.hail.firewall.receivers.ScreenLockModeReceiver
import com.aistra.hail.firewall.ui.MainActivity

/** Durable manual policy ledger. The UID journal remains the authority for mutation ownership. */
object ManualFirewallState {
    const val KEY_INTENT = "manual_firewall_intent_v2"
    const val KEY_REQUESTED = "manual_firewall_requested_v2"
    const val KEY_VERIFIED = "manual_firewall_verified_v2"
    const val KEY_PENDING_BLOCKS = "manual_firewall_pending_blocks_v2"
    const val KEY_PENDING_ALLOWS = "manual_firewall_pending_allows_v2"
    const val KEY_RETRYABLE = "manual_firewall_retryable_v2"
    const val KEY_BOOT = "manual_firewall_boot_v2"
    const val KEY_RECONCILING = "manual_firewall_reconciling_v2"
    const val KEY_LAST_REPORT = "manual_firewall_diagnostic_v2"
    const val KEY_PENDING_CHAIN = "manual_firewall_pending_chain_v2"
    const val KEY_FAILURE_COUNT = "manual_firewall_failure_count_v2"
    private const val KEY_FAILURE_KEYS = "manual_firewall_failure_keys_v2"
    const val KEY_PENDING_SCOPES = "manual_firewall_pending_scopes_v2"
    private const val KEY_IN_FLIGHT = "manual_firewall_in_flight_v2"
    private const val KEY_CHAIN_IN_FLIGHT = "manual_firewall_chain_in_flight_v2"

    fun intent(prefs: SharedPreferences): Boolean =
        prefs.getBoolean(KEY_INTENT, prefs.getBoolean(MainActivity.KEY_FIREWALL_ENABLED, false))
    fun requestedKeys(prefs: SharedPreferences): Set<String> = keys(prefs, KEY_REQUESTED)
    fun verifiedKeys(prefs: SharedPreferences): Set<String> = keys(prefs, KEY_VERIFIED)
    fun pendingBlocks(prefs: SharedPreferences): Set<String> = keys(prefs, KEY_PENDING_BLOCKS)
    fun pendingAllows(prefs: SharedPreferences): Set<String> = keys(prefs, KEY_PENDING_ALLOWS)
    fun pendingScopes(prefs: SharedPreferences): Set<String> = keys(prefs, KEY_PENDING_SCOPES)
    fun retryableKeys(prefs: SharedPreferences): Set<String> = keys(prefs, KEY_RETRYABLE)
    fun pendingChain(prefs: SharedPreferences): String = prefs.getString(KEY_PENDING_CHAIN, "").orEmpty()
        .takeIf { it == "ENABLE" || it == "DISABLE" }.orEmpty()
    fun hasPending(prefs: SharedPreferences): Boolean = pendingBlocks(prefs).isNotEmpty() ||
        pendingAllows(prefs).isNotEmpty() || pendingChain(prefs).isNotEmpty()
    fun protection(prefs: SharedPreferences): FirewallProtectionState {
        if (intent(prefs) && !prefs.contains(KEY_VERIFIED)) return FirewallProtectionState.RECOVERING
        val state = policy(prefs).protection(intent(prefs), prefs.getBoolean(KEY_RECONCILING, false))
        if (prefs.getBoolean(KEY_RECONCILING, false) && hasPending(prefs)) return FirewallProtectionState.RECOVERING
        return if (pendingChain(prefs).isNotEmpty() || prefs.getInt(KEY_FAILURE_COUNT, 0) > 0)
            if (verifiedKeys(prefs).isEmpty()) FirewallProtectionState.FAILED else FirewallProtectionState.PARTIAL
        else state
    }

    internal fun requestChain(prefs: SharedPreferences, enable: Boolean) {
        check(prefs.edit().putString(KEY_PENDING_CHAIN, if (enable) "ENABLE" else "DISABLE")
            .putBoolean(KEY_CHAIN_IN_FLIGHT, true).commit()) {
            "Could not persist firewall chain intent [POLICY_STORE_FAILED]"
        }
    }

    internal fun verifyChain(prefs: SharedPreferences) {
        check(prefs.edit().remove(KEY_PENDING_CHAIN).remove(KEY_CHAIN_IN_FLIGHT).commit()) { "Could not persist verified chain state [POLICY_STORE_FAILED]" }
    }

    internal fun recordScopeRequest(prefs: SharedPreferences, key: String, scope: String?, targets: Set<String>) {
        val edit = write(prefs, policy(prefs).request(targets, emptySet()))
            .putStringSet(KEY_PENDING_SCOPES, pendingScopes(prefs) + targets)
            .putStringSet(KEY_RETRYABLE, retryableKeys(prefs) - targets)
            .putStringSet(KEY_IN_FLIGHT, keys(prefs, KEY_IN_FLIGHT) + targets)
        listOf(MainActivity.KEY_MOBILE_ONLY_APPS, MainActivity.KEY_WIFI_ONLY_APPS).forEach { preference ->
            val existing = keys(prefs, preference)
            edit.putStringSet(preference, if (preference == scope) existing + key else existing - key)
        }
        check(edit.commit()) {
            "Could not persist scope transition [POLICY_STORE_FAILED]"
        }
    }

    fun recordRequest(prefs: SharedPreferences, blocks: Set<String>, allows: Set<String>,
        intent: Boolean? = null, replace: Boolean = false) {
        val next = policy(prefs).request(blocks, allows, replace)
        val edit = write(prefs, next).putStringSet(KEY_RETRYABLE, retryableKeys(prefs) - blocks - allows)
            .putStringSet(KEY_IN_FLIGHT, keys(prefs, KEY_IN_FLIGHT) + blocks + allows)
        if (intent != null) edit.putBoolean(KEY_INTENT, intent)
        check(edit.commit()) { "Could not persist firewall policy [POLICY_STORE_FAILED]" }
    }

    fun recordResults(prefs: SharedPreferences, blocks: Set<String>, allows: Set<String>,
        verifiedBlocks: Set<String>, verifiedAllows: Set<String>, retryable: Set<String> = emptySet()) {
        require(verifiedBlocks.all { it in blocks } && verifiedAllows.all { it in allows })
        val next = policy(prefs).complete(verifiedBlocks, verifiedAllows)
        check(write(prefs, next).putStringSet(KEY_PENDING_SCOPES, pendingScopes(prefs) - verifiedBlocks - verifiedAllows).putStringSet(KEY_RETRYABLE,
            (retryableKeys(prefs) - blocks - allows) + retryable.intersect(next.pendingBlocks + next.pendingAllows)).commit()) {
            "Could not persist verified firewall policy [POLICY_STORE_FAILED]"
        }
    }

    /** A failed live observation invalidates evidence without acquiring or releasing a rule. */
    fun invalidateVerification(prefs: SharedPreferences, targets: Set<String>) {
        if (targets.isEmpty()) return
        check(write(prefs, policy(prefs).invalidate(targets))
            .putStringSet(KEY_RETRYABLE, retryableKeys(prefs) - targets).commit()) {
            "Could not invalidate stale firewall verification [POLICY_STORE_FAILED]"
        }
    }

    /** A fresh exact-key observation may complete an existing claim, never create policy. */
    internal fun recordFreshVerification(prefs: SharedPreferences, currentBoot: Int, freshKeys: Set<String>) {
        if (!intent(prefs) || currentBoot < 0 || prefs.getInt(KEY_BOOT, -1) != currentBoot) return
        val verified = freshKeys.intersect(requestedKeys(prefs)) - pendingAllows(prefs) - pendingScopes(prefs)
        if (verified.isEmpty()) return
        recordDynamicResults(prefs, verified, emptySet(), verified, emptySet(), emptyMap())
    }

    fun recordDynamicRequest(prefs: SharedPreferences, blocks: Set<String>, allows: Set<String>) {
        check((blocks + allows).intersect(pendingScopes(prefs)).isEmpty()) {
            "A scope transition still requires verified restoration [UID_RULE_UNCERTAIN]"
        }
        recordRequest(prefs, blocks, allows)
    }

    /** Foreground restoration/focus changes share the durable ledger used by manual operations. */
    fun recordDynamicResults(prefs: SharedPreferences, blocks: Set<String>, allows: Set<String>,
        verifiedBlocks: Set<String>, verifiedAllows: Set<String>, errors: Map<String, String>) {
        require(verifiedBlocks.all { it in blocks } && verifiedAllows.all { it in allows })
        val targets = blocks + allows
        check(targets.intersect(pendingScopes(prefs)).isEmpty()) {
            "A dynamic update cannot complete a pending scope transition [UID_RULE_UNCERTAIN]"
        }
        val next = policy(prefs).complete(verifiedBlocks, verifiedAllows)
        val retry = errors.filter { (key, error) -> key in targets && FirewallRetryPolicy.mayRetry(listOf(error)) }.keys
        val previousFailures = keys(prefs, KEY_FAILURE_KEYS)
        // Older versions retained only an aggregate. Preserve that unknown portion until
        // a complete operation supplies classified results; a scoped success cannot clear it.
        val unknownFailures = (prefs.getInt(KEY_FAILURE_COUNT, 0) - previousFailures.size).coerceAtLeast(0)
        val remainingFailures = previousFailures - verifiedBlocks - verifiedAllows + errors.keys.intersect(targets)
        check(write(prefs, next)
            .putStringSet(KEY_PENDING_SCOPES, pendingScopes(prefs) - verifiedBlocks - verifiedAllows)
            .putStringSet(KEY_RETRYABLE, (retryableKeys(prefs) - targets) + retry.intersect(next.pendingBlocks + next.pendingAllows))
            .putStringSet(KEY_FAILURE_KEYS, remainingFailures)
            .putInt(KEY_FAILURE_COUNT, unknownFailures + remainingFailures.size)
            .putStringSet(KEY_IN_FLIGHT, keys(prefs, KEY_IN_FLIGHT) - targets).commit()) {
            "Could not persist dynamic firewall verification [POLICY_STORE_FAILED]"
        }
    }

    fun recordIntent(prefs: SharedPreferences, enabled: Boolean) {
        check(prefs.edit().putBoolean(KEY_INTENT, enabled).commit()) { "Could not persist firewall intent [POLICY_STORE_FAILED]" }
    }

    internal fun recordRetryability(prefs: SharedPreferences, errors: Map<String, String>) {
        val pending = pendingBlocks(prefs) + pendingAllows(prefs) +
            if (pendingChain(prefs).isNotEmpty()) setOf("_chain3") else emptySet()
        val global = errors.filterKeys { it.startsWith("_") }.values
        val next = retryableKeys(prefs).intersect(pending).toMutableSet()
        for (key in pending) {
            val failures = errors[key]?.let(::listOf) ?: global
            if (failures.isEmpty()) continue
            if (FirewallRetryPolicy.mayRetry(failures)) next.add(key) else next.remove(key)
        }
        check(prefs.edit().putStringSet(KEY_RETRYABLE, next).putInt(KEY_FAILURE_COUNT, errors.size)
            .putStringSet(KEY_FAILURE_KEYS, errors.keys)
            .remove(KEY_IN_FLIGHT).remove(KEY_CHAIN_IN_FLIGHT).commit()) {
            "Could not persist firewall retry state [POLICY_STORE_FAILED]"
        }
    }

    fun recordBoot(context: Context, prefs: SharedPreferences) {
        val boot = Settings.Global.getInt(context.contentResolver, Settings.Global.BOOT_COUNT, -1)
        if (boot >= 0) check(prefs.edit().putInt(KEY_BOOT, boot).commit()) {
            "Could not persist firewall boot identity [POLICY_STORE_FAILED]"
        }
    }

    /** A reboot invalidates evidence and must honor the existing automatic-start preferences. */
    fun initialize(context: Context, prefs: SharedPreferences, reboot: Boolean = false) {
        prefs.edit().putBoolean(KEY_RECONCILING, false).apply()
        val interrupted = keys(prefs, KEY_IN_FLIGHT).intersect(pendingBlocks(prefs) + pendingAllows(prefs)) +
            if (prefs.getBoolean(KEY_CHAIN_IN_FLIGHT, false) && pendingChain(prefs).isNotEmpty()) setOf("_chain3") else emptySet()
        if (interrupted.isNotEmpty()) {
            check(prefs.edit().putStringSet(KEY_RETRYABLE, retryableKeys(prefs) + interrupted)
                .remove(KEY_IN_FLIGHT).remove(KEY_CHAIN_IN_FLIGHT).commit()) {
                "Could not preserve interrupted policy [POLICY_STORE_FAILED]"
            }
        }
        val boot = Settings.Global.getInt(context.contentResolver, Settings.Global.BOOT_COUNT, -1)
        val previous = prefs.getInt(KEY_BOOT, -1)
        if (!reboot && previous >= 0 && boot == previous) return
        if (!reboot && previous < 0) {
            // Legacy active packages mixed manual and automatic claims. None are fresh evidence.
            val enabled = intent(prefs)
            val requested = migrationTargets(context, prefs)
            val automaticRetry = enabled && autoStartAllowed(context, prefs)
            check(prefs.edit().putInt(KEY_BOOT, boot).putBoolean(KEY_INTENT, enabled)
                .putBoolean(MainActivity.KEY_FIREWALL_ENABLED, false).remove(MainActivity.KEY_FIREWALL_SAVED_ELAPSED)
                .putStringSet(KEY_REQUESTED, requested).putStringSet(KEY_VERIFIED, emptySet())
                .putStringSet(KEY_PENDING_BLOCKS, if (enabled) requested else pendingBlocks(prefs))
                .putStringSet(KEY_RETRYABLE, if (automaticRetry) requested + "_chain3" else retryableKeys(prefs))
                .putString(KEY_PENDING_CHAIN, if (enabled) "ENABLE" else pendingChain(prefs)).commit()) {
                "Could not persist firewall migration [POLICY_STORE_FAILED]"
            }
            return
        }
        if (boot < 0 && !reboot) return
        val resume = intent(prefs) && autoStartAllowed(context, prefs)
        val requested = migrationTargets(context, prefs)
        check(prefs.edit().putInt(KEY_BOOT, boot).putBoolean(KEY_INTENT, resume)
            .putBoolean(MainActivity.KEY_FIREWALL_ENABLED, false).remove(MainActivity.KEY_FIREWALL_SAVED_ELAPSED)
            .putStringSet(MainActivity.KEY_ACTIVE_PACKAGES, emptySet())
            .putStringSet(KEY_REQUESTED, requested).putStringSet(KEY_VERIFIED, emptySet())
            .putStringSet(KEY_PENDING_BLOCKS, if (resume) requested else emptySet())
            .putStringSet(KEY_PENDING_ALLOWS, emptySet()).putStringSet(KEY_PENDING_SCOPES, emptySet())
            .putStringSet(KEY_RETRYABLE, if (resume) requested + "_chain3" else emptySet())
            .putString(KEY_PENDING_CHAIN, if (resume) "ENABLE" else "").putInt(KEY_FAILURE_COUNT, 0)
            .remove(KEY_FAILURE_KEYS)
            .commit()) { "Could not persist reboot reconciliation [POLICY_STORE_FAILED]" }
    }

    internal fun autoStartAllowed(context: Context, prefs: SharedPreferences): Boolean = when (WorkingMode.of(context)) {
        WorkingMode.SHIZUKU -> prefs.getBoolean(MainActivity.KEY_AUTO_ENABLE_ON_SHIZUKU_START, false)
        WorkingMode.ROOT -> prefs.getBoolean(MainActivity.KEY_APPLY_ROOT_RULES_AFTER_REBOOT, false)
        WorkingMode.LADB -> false
        WorkingMode.VPN -> true
    }

    private fun migrationTargets(context: Context, prefs: SharedPreferences): Set<String> {
        if (prefs.contains(KEY_REQUESTED)) return requestedKeys(prefs)
        val mode = FirewallUtils.firewallMode(prefs)
        val selected = if (mode == FirewallMode.WHITELIST) FirewallUtils.loadActivePackages(prefs) - FreezeFirewall.owners(prefs)
            else FirewallUtils.loadSelectedApps(context, prefs).toSet()
        return FirewallTargets.effectiveBlockList(mode, selected.toList(), ScreenLockModeReceiver.isDeviceLocked(context),
            FirewallTargets.parseAppModes(prefs.getString(MainActivity.KEY_APP_MODES, "{}"))).toSet()
    }

    private fun keys(prefs: SharedPreferences, key: String): Set<String> = prefs.getStringSet(key, emptySet()).orEmpty().toSet()
    private fun policy(prefs: SharedPreferences) = ManualFirewallPolicy(requestedKeys(prefs), verifiedKeys(prefs),
        pendingBlocks(prefs), pendingAllows(prefs))
    private fun write(prefs: SharedPreferences, value: ManualFirewallPolicy): SharedPreferences.Editor = prefs.edit()
        .putStringSet(KEY_REQUESTED, value.requested).putStringSet(KEY_VERIFIED, value.verified)
        .putStringSet(KEY_PENDING_BLOCKS, value.pendingBlocks).putStringSet(KEY_PENDING_ALLOWS, value.pendingAllows)
        .putLong(MainActivity.KEY_FIREWALL_UPDATE_TS, System.currentTimeMillis())
}
