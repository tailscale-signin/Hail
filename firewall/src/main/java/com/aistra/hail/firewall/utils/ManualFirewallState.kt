package com.aistra.hail.firewall.utils

import android.content.Context
import android.content.SharedPreferences
import android.provider.Settings
import com.aistra.hail.firewall.WorkingMode
import com.aistra.hail.firewall.FirewallMode
import com.aistra.hail.firewall.firewall.FirewallTargets
import com.aistra.hail.firewall.receivers.ScreenLockModeReceiver
import com.aistra.hail.firewall.ui.MainActivity
import org.json.JSONArray
import org.json.JSONObject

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
    const val KEY_LAST_REPORT_BOOT = "manual_firewall_diagnostic_boot_v2"
    const val KEY_LAST_REPORT_ELAPSED = "manual_firewall_diagnostic_elapsed_v2"
    const val KEY_PENDING_CHAIN = "manual_firewall_pending_chain_v2"
    const val KEY_FAILURE_COUNT = "manual_firewall_failure_count_v2"
    private const val KEY_FAILURE_KEYS = "manual_firewall_failure_keys_v2"
    private const val KEY_FAILURE_CATEGORIES = "manual_firewall_failure_categories_v2"
    const val KEY_PENDING_SCOPES = "manual_firewall_pending_scopes_v2"
    private const val KEY_IN_FLIGHT = "manual_firewall_in_flight_v2"
    private const val KEY_CHAIN_IN_FLIGHT = "manual_firewall_chain_in_flight_v2"

    fun intent(prefs: SharedPreferences): Boolean = FirewallControlRequests.pending(prefs)?.enabled
        ?: storedIntent(prefs)

    private fun storedIntent(prefs: SharedPreferences): Boolean =
        prefs.getBoolean(KEY_INTENT, prefs.getBoolean(MainActivity.KEY_FIREWALL_ENABLED, false))

    /** A queued profile On authorizes its snapshot, not the selection left by preceding work. */
    internal fun existingSelectionIntent(prefs: SharedPreferences): Boolean {
        val request = FirewallControlRequests.pending(prefs)
        return if (request?.profileId != null || request?.profileJson != null) storedIntent(prefs)
        else request?.enabled ?: storedIntent(prefs)
    }
    fun requestedKeys(prefs: SharedPreferences): Set<String> = keys(prefs, KEY_REQUESTED)
    fun verifiedKeys(prefs: SharedPreferences): Set<String> = keys(prefs, KEY_VERIFIED)
    fun pendingBlocks(prefs: SharedPreferences): Set<String> = keys(prefs, KEY_PENDING_BLOCKS)
    fun pendingAllows(prefs: SharedPreferences): Set<String> = keys(prefs, KEY_PENDING_ALLOWS)
    fun pendingScopes(prefs: SharedPreferences): Set<String> = keys(prefs, KEY_PENDING_SCOPES)
    fun retryableKeys(prefs: SharedPreferences): Set<String> = keys(prefs, KEY_RETRYABLE)
    fun pendingChain(prefs: SharedPreferences): String = prefs.getString(KEY_PENDING_CHAIN, "").orEmpty()
        .takeIf { it == "ENABLE" || it == "DISABLE" }.orEmpty()
    internal fun hasInFlightMutation(prefs: SharedPreferences): Boolean =
        keys(prefs, KEY_IN_FLIGHT).isNotEmpty() || prefs.getBoolean(KEY_CHAIN_IN_FLIGHT, false)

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
        check(writeFailures(prefs.edit().remove(KEY_PENDING_CHAIN).remove(KEY_CHAIN_IN_FLIGHT),
            failures(prefs).complete(setOf("_chain3"))).commit()) { "Could not persist verified chain state [POLICY_STORE_FAILED]" }
    }

    internal fun recordScopeRequest(prefs: SharedPreferences, key: String, scope: String?, targets: Set<String>) {
        recordScopeRequests(prefs, setOf(key), scope, targets)
    }

    /** Selection, requested scope and invalidated evidence change in one durable batch. */
    internal fun recordScopeRequests(prefs: SharedPreferences, selectedKeys: Set<String>, scope: String?, targets: Set<String>) {
        require(scope == null || scope == MainActivity.KEY_MOBILE_ONLY_APPS) { "Unsupported network scope" }
        val edit = write(prefs, policy(prefs).request(targets, emptySet()))
            .putStringSet(KEY_PENDING_SCOPES, pendingScopes(prefs) + targets)
            .putStringSet(KEY_RETRYABLE, retryableKeys(prefs) - targets)
            .putStringSet(KEY_IN_FLIGHT, keys(prefs, KEY_IN_FLIGHT) + targets)
        val existing = keys(prefs, MainActivity.KEY_MOBILE_ONLY_APPS)
        edit.putStringSet(MainActivity.KEY_MOBILE_ONLY_APPS,
            if (scope == MainActivity.KEY_MOBILE_ONLY_APPS) existing + selectedKeys else existing - selectedKeys)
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
        check(writeFailures(write(prefs, next)
            .putStringSet(KEY_PENDING_SCOPES, pendingScopes(prefs) - verifiedBlocks - verifiedAllows)
            .putStringSet(KEY_RETRYABLE,
                (retryableKeys(prefs) - blocks - allows) + retryable.intersect(next.pendingBlocks + next.pendingAllows)),
            failures(prefs).complete(verifiedBlocks + verifiedAllows)).commit()) {
            "Could not persist verified firewall policy [POLICY_STORE_FAILED]"
        }
    }

    /** Caller proves exact-user absence and no journaled ownership. Preserve selection
     * for a reinstall, but never count an absent package as a verified network block.
     */
    internal fun retireAbsentRequests(prefs: SharedPreferences, absent: Set<String>) {
        if (absent.isEmpty()) return
        val current = policy(prefs)
        val next = current.copy(requested = current.requested - absent, verified = current.verified - absent,
            pendingBlocks = current.pendingBlocks - absent, pendingAllows = current.pendingAllows - absent)
        check(writeFailures(write(prefs, next)
            .putStringSet(KEY_PENDING_SCOPES, pendingScopes(prefs) - absent)
            .putStringSet(KEY_RETRYABLE, retryableKeys(prefs) - absent)
            .putStringSet(KEY_IN_FLIGHT, keys(prefs, KEY_IN_FLIGHT) - absent),
            failures(prefs).complete(absent)).commit()) { "Could not retire absent app requests [POLICY_STORE_FAILED]" }
    }

    /** A failed live observation invalidates evidence without acquiring or releasing a rule. */
    fun invalidateVerification(prefs: SharedPreferences, targets: Set<String>) {
        if (targets.isEmpty()) return
        // Evidence loss must not cancel already authorized transient recovery debt.
        // It also must not grant a retry to an unclassified or permanently refused claim.
        check(write(prefs, policy(prefs).invalidate(targets)).commit()) {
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
        val retained = failures(prefs).complete(verifiedBlocks + verifiedAllows)
            .record(errors.filterKeys { it in targets })
        check(writeFailures(write(prefs, next)
            .putStringSet(KEY_PENDING_SCOPES, pendingScopes(prefs) - verifiedBlocks - verifiedAllows)
            .putStringSet(KEY_RETRYABLE, (retryableKeys(prefs) - targets) + retry.intersect(next.pendingBlocks + next.pendingAllows))
            .putStringSet(KEY_IN_FLIGHT, keys(prefs, KEY_IN_FLIGHT) - targets), retained).commit()) {
            "Could not persist dynamic firewall verification [POLICY_STORE_FAILED]"
        }
    }

    fun recordIntent(prefs: SharedPreferences, enabled: Boolean) {
        check(prefs.edit().putBoolean(KEY_INTENT, enabled).commit()) { "Could not persist firewall intent [POLICY_STORE_FAILED]" }
    }

    /** Caller holds stateLock. A queued invert chooses from the current durable intent. */
    internal fun prepareToggle(prefs: SharedPreferences, requested: Boolean?, onlyIfRequested: Boolean = false): Boolean? {
        val current = intent(prefs)
        if (onlyIfRequested && !current) return null
        val enable = requested ?: !current
        if (enable) recordIntent(prefs, true) else {
            val cleanup = requestedKeys(prefs) + verifiedKeys(prefs) + pendingBlocks(prefs) + pendingAllows(prefs)
            // Persist cancellation and cleanup debt before optional diagnostics can suspend.
            check(write(prefs, policy(prefs).request(emptySet(), cleanup, replace = true))
                .putBoolean(KEY_INTENT, false)
                .putStringSet(KEY_RETRYABLE, retryableKeys(prefs) - cleanup)
                .putStringSet(KEY_IN_FLIGHT, keys(prefs, KEY_IN_FLIGHT) + cleanup)
                .putString(KEY_PENDING_CHAIN, "DISABLE").putBoolean(KEY_CHAIN_IN_FLIGHT, true).commit()) {
                "Could not persist firewall stop intent [POLICY_STORE_FAILED]"
            }
        }
        return enable
    }

    internal fun recordAttempt(prefs: SharedPreferences, targets: Set<String>) {
        check(prefs.edit().putStringSet(KEY_IN_FLIGHT, keys(prefs, KEY_IN_FLIGHT) + targets).commit()) {
            "Could not persist firewall attempt [POLICY_STORE_FAILED]"
        }
    }

    internal fun recordBackendReady(prefs: SharedPreferences) {
        val ledger = failures(prefs)
        val pending = pendingAllows(prefs) + (if (intent(prefs))
            pendingBlocks(prefs).intersect(requestedKeys(prefs)) else emptySet()) +
            (if (pendingChain(prefs).isNotEmpty()) setOf("_chain3") else emptySet())
        val rearmed = ledger.transientTargets(pending) - retryableKeys(prefs)
        if ("_backend" !in keys(prefs, KEY_FAILURE_KEYS) && rearmed.isEmpty()) return
        check(writeFailures(prefs.edit().putStringSet(KEY_RETRYABLE, retryableKeys(prefs) + rearmed),
            ledger.complete(setOf("_backend"))).commit()) {
            "Could not persist backend recovery [POLICY_STORE_FAILED]"
        }
    }

    internal fun recordRetryability(prefs: SharedPreferences, errors: Map<String, String>, fullyResolved: Boolean = false) {
        val pending = pendingBlocks(prefs) + pendingAllows(prefs) +
            if (pendingChain(prefs).isNotEmpty()) setOf("_chain3") else emptySet()
        // Readiness/chain failures block this operation's recorded targets. Other global
        // failures (for example a watcher error) are not evidence that every UID write failed.
        val global = errors.filterKeys { it == "_backend" || it == "_chain3" }.values
        val attempted = keys(prefs, KEY_IN_FLIGHT) + errors.keys +
            if (prefs.getBoolean(KEY_CHAIN_IN_FLIGHT, false)) setOf("_chain3") else emptySet()
        val next = retryableKeys(prefs).intersect(pending).toMutableSet()
        val evidence = errors.toMutableMap()
        for (key in pending) {
            val failures = errors[key]?.let(::listOf) ?: if (key in attempted) global else emptyList()
            if (failures.isEmpty()) continue
            if (FirewallRetryPolicy.mayRetry(failures)) next.add(key) else next.remove(key)
            if (key !in evidence) evidence[key] = failures.joinToString(" ")
        }
        val previous = failures(prefs)
        // A newly present verified request resolves only an exact, obsolete
        // no-target failure. Unrelated and legacy failure evidence stays intact.
        val requested = requestedKeys(prefs)
        val withTargets = if (verifiedKeys(prefs).any { it in requested } &&
            previous.failures["_firewall"] == setOf("NO_TARGETS")) previous.complete(setOf("_firewall")) else previous
        val retained = withTargets.record(evidence, fullyResolved && errors.isEmpty() && !hasPending(prefs))
        check(writeFailures(prefs.edit().putStringSet(KEY_RETRYABLE, next)
            .remove(KEY_IN_FLIGHT).remove(KEY_CHAIN_IN_FLIGHT), retained).commit()) {
            "Could not persist firewall retry state [POLICY_STORE_FAILED]"
        }
    }

    private fun helperUpgradeTargets(prefs: SharedPreferences): Set<String> {
        val pending = pendingAllows(prefs) + if (intent(prefs))
            pendingBlocks(prefs).intersect(requestedKeys(prefs)) else emptySet()
        return failures(prefs).helperUpgradeTargets(pending)
    }

    internal fun hasHelperUpgradeDebt(prefs: SharedPreferences): Boolean =
        helperUpgradeTargets(prefs).isNotEmpty()

    /** Caller holds stateLock and has confirmed the current compatible helper identity. */
    internal fun rearmHelperUpgradeRetries(prefs: SharedPreferences) {
        val eligible = helperUpgradeTargets(prefs) - retryableKeys(prefs)
        if (eligible.isEmpty()) return
        check(prefs.edit().putStringSet(KEY_RETRYABLE, retryableKeys(prefs) + eligible).commit()) {
            "Could not persist helper upgrade recovery [POLICY_STORE_FAILED]"
        }
    }

    fun pendingDiagnostics(prefs: SharedPreferences): FirewallPendingDiagnostics = failures(prefs).diagnostics(
        pendingBlocks(prefs) + pendingAllows(prefs), retryableKeys(prefs))

    internal fun diagnosticHistory(prefs: SharedPreferences, boot: Int, now: Long): FirewallDiagnosticHistory =
        FirewallDiagnosticHistory.from(prefs.getInt(KEY_LAST_REPORT_BOOT, -1),
            prefs.getLong(KEY_LAST_REPORT_ELAPSED, -1), boot, now)

    internal fun recordDiagnostic(prefs: SharedPreferences, receipt: FirewallOperationReceipt, boot: Int, now: Long) {
        prefs.edit().putString(KEY_LAST_REPORT, receipt.diagnosticSummary())
            .putInt(KEY_LAST_REPORT_BOOT, boot).putLong(KEY_LAST_REPORT_ELAPSED, now).apply()
    }

    fun recordBoot(context: Context, prefs: SharedPreferences) {
        val boot = Settings.Global.getInt(context.contentResolver, Settings.Global.BOOT_COUNT, -1)
        if (boot >= 0) check(prefs.edit().putInt(KEY_BOOT, boot).commit()) {
            "Could not persist firewall boot identity [POLICY_STORE_FAILED]"
        }
    }

    /** A reboot invalidates evidence and must honor the existing automatic-start preferences. */
    fun initialize(context: Context, prefs: SharedPreferences, reboot: Boolean = false) {
        FirewallControlRequests.prepareForBoot(context, prefs)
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
            val enabled = existingSelectionIntent(prefs)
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
        val resume = existingSelectionIntent(prefs) && autoStartAllowed(context, prefs)
        val requested = migrationTargets(context, prefs)
        check(prefs.edit().putInt(KEY_BOOT, boot).putBoolean(KEY_INTENT, resume)
            .putBoolean(MainActivity.KEY_FIREWALL_ENABLED, false).remove(MainActivity.KEY_FIREWALL_SAVED_ELAPSED)
            .putStringSet(MainActivity.KEY_ACTIVE_PACKAGES, emptySet())
            .putStringSet(KEY_REQUESTED, requested).putStringSet(KEY_VERIFIED, emptySet())
            .putStringSet(KEY_PENDING_BLOCKS, if (resume) requested else emptySet())
            .putStringSet(KEY_PENDING_ALLOWS, emptySet()).putStringSet(KEY_PENDING_SCOPES, emptySet())
            .putStringSet(KEY_RETRYABLE, if (resume) requested + "_chain3" else emptySet())
            .putString(KEY_PENDING_CHAIN, if (resume) "ENABLE" else "").putInt(KEY_FAILURE_COUNT, 0)
            .remove(KEY_FAILURE_KEYS).remove(KEY_FAILURE_CATEGORIES)
            .commit()) { "Could not persist reboot reconciliation [POLICY_STORE_FAILED]" }
    }

    internal fun autoStartAllowed(context: Context, prefs: SharedPreferences): Boolean = when (WorkingMode.of(context)) {
        WorkingMode.SHIZUKU -> prefs.getBoolean(MainActivity.KEY_AUTO_ENABLE_ON_SHIZUKU_START, false)
        WorkingMode.ROOT -> prefs.getBoolean(MainActivity.KEY_APPLY_ROOT_RULES_AFTER_REBOOT, false)
        WorkingMode.LADB -> false
    }

    private fun migrationTargets(context: Context, prefs: SharedPreferences): Set<String> {
        if (prefs.contains(KEY_REQUESTED)) return requestedKeys(prefs)
        val mode = FirewallUtils.firewallMode(prefs)
        val selected = if (mode == FirewallMode.WHITELIST) FirewallUtils.loadActivePackages(prefs) - FreezeFirewall.owners(prefs)
            else FirewallUtils.loadSelectedApps(context, prefs).toSet()
        return FirewallTargets.effectiveBlockList(mode, selected.toList(), ScreenLockModeReceiver.isDeviceLocked(context),
            FirewallTargets.parseAppModes(prefs.getString(MainActivity.KEY_APP_MODES, "{}"))).toSet()
    }

    internal fun failureCategories(prefs: SharedPreferences): Map<String, Set<String>> = failures(prefs).failures

    private fun failures(prefs: SharedPreferences): FirewallFailureLedger {
        val known = keys(prefs, KEY_FAILURE_KEYS)
        val raw = prefs.getString(KEY_FAILURE_CATEGORIES, null)?.takeIf { it.length <= 1_048_576 }
        val saved = raw?.let { runCatching { JSONObject(it) }.getOrNull() }
        val categories = known.associateWith { key ->
            val values = saved?.optJSONArray(key)
            FirewallFailureCategories.sanitize(buildList {
                for (i in 0 until minOf(values?.length() ?: 0, 64)) add(values?.optString(i).orEmpty())
            }).ifEmpty { setOf("UNCLASSIFIED") }
        }
        return FirewallFailureLedger(categories, (prefs.getInt(KEY_FAILURE_COUNT, 0) - known.size).coerceAtLeast(0))
    }

    private fun writeFailures(editor: SharedPreferences.Editor, value: FirewallFailureLedger): SharedPreferences.Editor {
        val categories = JSONObject()
        value.failures.forEach { (key, codes) -> categories.put(key, JSONArray(FirewallFailureCategories.sanitize(codes).toList())) }
        return editor.putStringSet(KEY_FAILURE_KEYS, value.failures.keys)
            .putInt(KEY_FAILURE_COUNT, value.count).putString(KEY_FAILURE_CATEGORIES, categories.toString())
    }

    private fun keys(prefs: SharedPreferences, key: String): Set<String> = prefs.getStringSet(key, emptySet()).orEmpty().toSet()
    private fun policy(prefs: SharedPreferences) = ManualFirewallPolicy(requestedKeys(prefs), verifiedKeys(prefs),
        pendingBlocks(prefs), pendingAllows(prefs))
    private fun write(prefs: SharedPreferences, value: ManualFirewallPolicy): SharedPreferences.Editor = prefs.edit()
        .putStringSet(KEY_REQUESTED, value.requested).putStringSet(KEY_VERIFIED, value.verified)
        .putStringSet(KEY_PENDING_BLOCKS, value.pendingBlocks).putStringSet(KEY_PENDING_ALLOWS, value.pendingAllows)
        .putLong(MainActivity.KEY_FIREWALL_UPDATE_TS, System.currentTimeMillis())
}
