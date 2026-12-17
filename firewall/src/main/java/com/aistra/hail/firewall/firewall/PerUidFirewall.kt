package com.aistra.hail.firewall.firewall

import android.content.Context
import android.os.Build
import android.os.SystemClock
import android.util.Log
import com.aistra.hail.firewall.WorkingMode
import com.aistra.hail.firewall.FirewallMode
import com.aistra.hail.firewall.daemon.PersistentDaemonManager
import com.aistra.hail.firewall.daemon.DaemonProtocol
import com.aistra.hail.firewall.shell.RootUidFirewallSession
import com.aistra.hail.firewall.shell.RootCommandExchange
import com.aistra.hail.firewall.shizuku.ShizukuUserServiceManager
import com.aistra.hail.firewall.shizuku.HelperMigrationPolicy
import com.aistra.hail.firewall.shizuku.ShizukuShellExecutor
import com.aistra.hail.firewall.ui.MainActivity
import com.aistra.hail.firewall.utils.AppIds
import com.aistra.hail.firewall.utils.AppKey
import com.aistra.hail.firewall.utils.FirewallControlRequests
import com.aistra.hail.firewall.utils.MultiUserApps
import com.aistra.hail.firewall.utils.ShizukuPackageResolver
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.withContext
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import rikka.shizuku.Shizuku

object PerUidFirewall {

    private const val TAG = "PerUidFirewall"
    private const val CHAIN_OEM_DENY_3 = 9
    private const val CHAIN_METERED_DENY_ADMIN = 12
    const val RULE_DEFAULT = 0
    const val RULE_DENY = 2
    // Keep in sync with SystemDaemon.FW_UID_RULES_COMMAND.
    private const val DAEMON_BATCH_COMMAND = "fw-uid-rules"
    private const val DAEMON_CHAIN_COMMAND = "fw-chain"
    private const val MAX_RULE_BATCH = 128
    // Keep in sync with SystemDaemon.MAX_COMMAND_LENGTH.
    private const val MAX_BATCH_COMMAND_LENGTH = 4096
    private const val DAEMON_ASSET_NAME = "daemon.bin"
    // Cache identity follows the bundled DEX content, not library version metadata.

    const val UNRESOLVED_UID_ERROR = "unresolved-uid"
    private const val NO_RESULT_ERROR = "helper returned no result"
    private const val OUTDATED_HELPER_ERROR = "invalid uid rule"

    data class RuleOutcome(val success: Boolean, val error: String)

    private val OK = RuleOutcome(true, "")
    private val mutationLock = Mutex()
    private val diagnosticProbe = BoundedDiagnosticProbe<Pair<String, String>>(
        CoroutineScope(SupervisorJob() + Dispatchers.IO), timeoutMillis = 400)
    internal suspend fun <T> withMutationLock(block: suspend () -> T): T = mutationLock.withLock { block() }
    @Volatile var lastError: String = ""
        private set

    suspend fun setRules(context: Context, rules: List<Pair<String, Int>>): List<RuleOutcome> =
        setRulesInternal(context, rules, temporary = false)

    /** Lockdown owns the all-network chain independently of metered-only policy. */
    suspend fun setAlwaysRules(context: Context, rules: List<Pair<String, Int>>,
        expectedUids: Map<String, Int> = emptyMap()): List<RuleOutcome> =
        setRulesInternal(context, rules, temporary = false, always = true, expectedUids = expectedUids)

    /**
     * Reassert only an already owned, settled deny that was externally reset to its
     * original default. Callers hold FirewallUtils.stateLock and admit current policy
     * again here; regular enable/toggle operations never use this exception.
     *
     * The expected UID is mandatory, anonymous/leased/pending journal rows are refused,
     * and a helper without checked compare-and-set support cannot repair anything.
     * Only the currently requested DENY chain is considered: scope-cleanup DEFAULT
     * writes remain the responsibility of normal reconciliation.
     */
    internal suspend fun repairOwnedDenies(context: Context, expectedUids: Map<String, Int>, always: Boolean,
        admissionCheck: suspend (String) -> Boolean): Map<String, RuleOutcome> = withContext(Dispatchers.IO) {
        val expected = expectedUids.toMap()
        if (expected.isEmpty()) return@withContext emptyMap()
        if (Build.VERSION.SDK_INT < 33) return@withContext expected.mapValues {
            RuleOutcome(false, "Owned deny recovery requires Android 13 [UID_CAPABILITY_UNAVAILABLE]")
        }
        mutationLock.withLock {
            withContext(NonCancellable) {
                try {
                    repairOwnedDeniesLocked(context, expected, always, admissionCheck)
                } catch (cancelled: java.util.concurrent.CancellationException) {
                    throw cancelled
                } catch (failure: Exception) {
                    expected.mapValues { RuleOutcome(false, failureText(failure)) }
                }
            }
        }
    }

    private fun denyRepairChains(context: Context, key: String, always: Boolean): List<Int> =
        if (always) listOf(CHAIN_OEM_DENY_3) else
            chainsFor(mobileOnlyKeys(context), MultiUserApps.isEnabled(context), false, key, RULE_DENY)

    private suspend fun repairOwnedDeniesLocked(context: Context, expected: Map<String, Int>, always: Boolean,
        admissionCheck: suspend (String) -> Boolean): Map<String, RuleOutcome> {
        val refused = RuleOutcome(false, "Deny recovery is no longer admitted by current policy [UID_RULE_CONFLICT]")
        val prepared = expected.mapValues { (key, uid) ->
            prepare(context, key, RULE_DENY, denyRepairChains(context, key, always), uid)
        }
        val outcomes = linkedMapOf<String, RuleOutcome>()
        prepared.forEach { (key, app) -> if (app is Prepared.Skipped) outcomes[key] = app.outcome }
        val applicable = prepared.values.filterIsInstance<Prepared.Applicable>()
        val batch = applicable.flatMap { it.rules }.distinctBy { it.uid to it.chain }
        if (batch.isEmpty()) return outcomes
        val journal = FirewallJournal(context)
        val observations = readRules(context, batch)
        if (!observations.checked) {
            applicable.forEach { outcomes[it.key] = RuleOutcome(false,
                "Owned deny recovery needs checked helper support [UID_CAPABILITY_UNAVAILABLE]") }
            return outcomes
        }
        val observed = batch.mapIndexed { index, rule -> (rule.uid to rule.chain) to observations.values[index] }.toMap()
        val admitted = linkedMapOf<Pair<Int, Int>, MutableSet<String>>()
        suspend fun stillAdmitted(key: String, rule: UidRule): Boolean {
            if (!admissionCheck(key)) return false
            val current = prepare(context, key, RULE_DENY, denyRepairChains(context, key, always), expected.getValue(key))
            return current is Prepared.Applicable && current.rules.any { it.uid == rule.uid && it.chain == rule.chain } &&
                admissionCheck(key)
        }
        for (app in applicable) {
            // DENY has exactly one effective chain; it never includes scope cleanup.
            val rule = app.rules.single()
            val target = rule.uid to rule.chain
            val read = observed.getValue(target)
            val value = read.getOrNull()
            val error = if (value == null) FirewallBackendReply.detail(checkNotNull(read.exceptionOrNull()))
                else FirewallOwnership.ownedDenyRepairError(journal.records[target], app.key, rule.uid,
                    expected.getValue(app.key), value, rule.rule)
            when {
                error != null -> outcomes[app.key] = RuleOutcome(false, error)
                !stillAdmitted(app.key, rule) -> outcomes[app.key] = refused
                else -> admitted.getOrPut(target) { linkedSetOf() }.add(app.key)
            }
        }
        val pending = batch.filter { (it.uid to it.chain) in admitted }.map { it.copy(expected = RULE_DEFAULT) }
        if (pending.isEmpty()) return outcomes
        val before = pending.associate { rule -> (rule.uid to rule.chain) to journal.records.getValue(rule.uid to rule.chain) }
        pending.forEach { rule ->
            val target = rule.uid to rule.chain
            // Preserve the exact original keys; this path never claims a new owner.
            journal.records[target] = before.getValue(target).copy(pending = RULE_DENY)
        }
        journal.save()
        val dispatchable = mutableListOf<UidRule>()
        val applied = mutableListOf<RuleOutcome>()
        val undispatched = before.keys.toMutableSet()
        var stopped = refused
        try {
            // Bound each call to one helper chunk. Recheck policy and installation
            // after every preceding chunk, rather than admitting the entire batch.
            for (chunk in chunkRules(pending)) {
                val current = chunk.filter { rule ->
                    val target = rule.uid to rule.chain
                    val keys = admitted.getValue(target)
                    val cancelled = keys.filterNot { stillAdmitted(it, rule) }
                    cancelled.forEach { outcomes[it] = refused }
                    keys.removeAll(cancelled.toSet())
                    if (keys.isEmpty()) journal.records[target] = before.getValue(target)
                    keys.isNotEmpty()
                }
                journal.save()
                if (current.isEmpty()) continue
                // Once dispatch starts the outcome may be uncertain; retain its
                // pending records even if the call throws or loses its reply.
                current.forEach { undispatched.remove(it.uid to it.chain) }
                dispatchable += current
                val reply = dispatch(context, current, observations = observations)
                val results = if (reply.size == current.size) reply else current.map {
                    RuleOutcome(false, "Deny recovery reply count is uncertain [UID_BATCH_REPLY_UNCERTAIN]")
                }
                applied += results
                if (results.any { uncertainOutcome(it.error) }) {
                    stopped = RuleOutcome(false, "Earlier deny recovery outcome is uncertain [UID_BATCH_REPLY_UNCERTAIN]")
                    break
                }
            }
        } finally {
            // No write was attempted for these rows. Keep their exact settled
            // ownership, including when admission changes or a prior chunk fails.
            undispatched.forEach { target ->
                journal.records[target] = before.getValue(target)
                admitted.getValue(target).forEach { key -> outcomes.putIfAbsent(key, stopped) }
            }
            journal.save()
        }
        if (dispatchable.isEmpty()) return outcomes
        val needsChain = dispatchable.any { it.chain == CHAIN_OEM_DENY_3 }
        val chainBefore = if (needsChain) chainEnabledResult(context) else Result.success(true)
        val readback = readRules(context, dispatchable)
        val chainAfter = if (needsChain) chainEnabledResult(context) else Result.success(true)
        val chainError = if (needsChain) FirewallRuleVerification.chainError(chainBefore, chainAfter) else null
        dispatchable.forEachIndexed { index, rule ->
            val target = rule.uid to rule.chain
            val keys = admitted.getValue(target)
            var outcome = applied.getOrElse(index) { RuleOutcome(false, NO_RESULT_ERROR) }
            if (outcome.success) {
                val error = when {
                    !readback.checked || readback.backend != observations.backend || !observations.current(context) ||
                        !readback.current(context) || (observations.backend == WorkingMode.SHIZUKU &&
                        !FirewallObservationFence.sameEpoch(observations.binding, readback.binding)) ->
                        "Backend changed during deny recovery readback [UID_READBACK_UNAVAILABLE]"
                    rule.chain == CHAIN_OEM_DENY_3 && chainError != null -> chainError
                    else -> FirewallRuleVerification.ruleError(journal.records[target], keys.first(), readback.values[index])
                }
                outcome = if (error == null) OK else RuleOutcome(false, error)
                if (outcome.success) journal.records[target] = journal.records.getValue(target).copy(last = RULE_DENY, pending = null)
            }
            keys.forEach { key -> outcomes[key] = if (outcome.success && !stillAdmitted(key, rule)) refused else outcome }
        }
        journal.save()
        return outcomes
    }

    /** Retire only the original empty UID; never resolve a replacement into a cleanup write. */
    suspend fun releaseRetiredAlwaysRule(context: Context, key: String, originalUid: Int): RuleOutcome = withContext(Dispatchers.IO) {
        if (originalUid < 0 || originalUid / AppIds.PER_USER_RANGE != context.applicationInfo.uid / AppIds.PER_USER_RANGE)
            return@withContext RuleOutcome(false, "Original UID cannot be safely inspected in this Android profile")
        mutationLock.withLock {
            withContext(NonCancellable) cleanup@ {
                val currentPackages = foregroundGroup(context, originalUid)
                if (currentPackages.isNotEmpty()) return@cleanup RuleOutcome(false, "Original UID has installed apps; cleanup requires review")
                val journal = FirewallJournal(context)
                val target = originalUid to CHAIN_OEM_DENY_3
                val record = journal.records[target] ?: return@cleanup OK
                if (key !in record.keys) return@cleanup RuleOutcome(false, "Original UID is not owned by this lockdown")
                val rule = UidRule(originalUid, record.baseline, CHAIN_OEM_DENY_3)
                val observations = readRules(context, listOf(rule))
                val observed = observations.values.single().getOrNull()
                    ?: return@cleanup RuleOutcome(false, "Original UID readback is unavailable")
                FirewallOwnership.error(record, observed, record.baseline)?.let { return@cleanup RuleOutcome(false, it) }
                journal.records[target] = record.copy(pending = record.baseline)
                journal.save()
                val result = dispatch(context, listOf(rule.copy(expected = observed)), observations = observations).single()
                if (result.success) { journal.records.remove(target); journal.save() }
                result
            }
        }
    }

    suspend fun setForegroundRules(context: Context, rules: List<Pair<String, Int>>, expectedForeground: String? = null): List<RuleOutcome> =
        setRulesInternal(context, rules, temporary = true, expectedForeground = expectedForeground)

    /**
     * Revalidate cached protection without changing rules or claiming foreign ownership.
     * Results preserve input order; shared UIDs are observed once for each required chain.
     * A UID deny on OEM_DENY_3 is effective only while that chain remains enabled.
     */
    suspend fun verifyOwnedRules(context: Context, keys: List<String>): List<RuleOutcome> = verifyRules(context, keys, false)

    suspend fun verifyAlwaysRules(context: Context, keys: List<String>,
        expectedUids: Map<String, Int> = emptyMap()): List<RuleOutcome> = verifyRules(context, keys, true, expectedUids)

    private suspend fun verifyRules(context: Context, keys: List<String>, always: Boolean,
        expectedUids: Map<String, Int> = emptyMap()): List<RuleOutcome> = withContext(Dispatchers.IO) {
        if (keys.isEmpty()) return@withContext emptyList()
        if (Build.VERSION.SDK_INT < 33) {
            return@withContext keys.map { RuleOutcome(false, "UID verification is unavailable [UID_CAPABILITY_UNAVAILABLE]") }
        }
        mutationLock.withLock {
            try {
                val backend = WorkingMode.of(context)
                val mobileOnly = mobileOnlyKeys(context)
                val perCopy = MultiUserApps.isEnabled(context)
                val prepared = keys.map { key ->
                    prepare(context, key, RULE_DENY, if (always) listOf(CHAIN_OEM_DENY_3)
                        else chainsFor(mobileOnly, perCopy, false, key, RULE_DENY), expectedUids[key])
                }
                val batch = prepared.filterIsInstance<Prepared.Applicable>().flatMap { it.rules }
                    .distinctBy { it.uid to it.chain }
                if (batch.isEmpty()) return@withLock prepared.map { outcomeOf(it, emptyMap()) }
                val journal = FirewallJournal(context)
                val needsChain = batch.any { it.chain == CHAIN_OEM_DENY_3 }
                val initialBinding = if (backend == WorkingMode.SHIZUKU) {
                    val helper = ShizukuUserServiceManager.obtainForFirewall(context)
                    checkNotNull(ShizukuUserServiceManager.bindingEpoch(helper))
                } else null
                val before = if (needsChain) chainEnabledResult(context) else Result.success(true)
                val observations = readRules(context, batch)
                val after = if (needsChain) chainEnabledResult(context) else Result.success(true)
                val chainError = if (needsChain) FirewallRuleVerification.chainError(before, after) else null
                val values = batch.mapIndexed { index, rule ->
                    (rule.uid to rule.chain) to observations.values[index]
                }.toMap()
                if (observations.backend != backend || !observations.current(context) ||
                    (backend == WorkingMode.SHIZUKU && !FirewallObservationFence.sameEpoch(initialBinding, observations.binding))) {
                    return@withLock keys.map { RuleOutcome(false, "Backend changed during verification [UID_READBACK_UNAVAILABLE]") }
                }
                val outcomes = prepared.map { app ->
                    when (app) {
                        is Prepared.Skipped -> app.outcome
                        is Prepared.Applicable -> {
                            val actualUid = resolveUidChecked(context, app.key)
                            if (!FirewallObservationFence.sameUid(app.rules.first().uid, actualUid) ||
                                (expectedUids[app.key]?.let { it != actualUid } == true))
                                return@map RuleOutcome(false, "Installation identity changed during readback [UID_UNRESOLVED]")
                            val error = app.rules.firstNotNullOfOrNull { rule ->
                                if (rule.chain == CHAIN_OEM_DENY_3 && chainError != null) chainError
                                else FirewallRuleVerification.ruleError(journal.records[rule.uid to rule.chain], app.key,
                                    checkNotNull(values[rule.uid to rule.chain]))
                            }
                            if (error == null) OK else RuleOutcome(false, error)
                        }
                    }
                }
                if (observations.current(context)) outcomes else
                    keys.map { RuleOutcome(false, "Backend changed while confirming installation identities [UID_READBACK_UNAVAILABLE]") }
            } catch (cancelled: java.util.concurrent.CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                keys.map { RuleOutcome(false, FirewallRuleVerification.unavailableError(failure)) }
            }
        }
    }

    private suspend fun setRulesInternal(context: Context, rules: List<Pair<String, Int>>, temporary: Boolean,
        expectedForeground: String? = null, always: Boolean = false,
        expectedUids: Map<String, Int> = emptyMap()): List<RuleOutcome> = withContext(Dispatchers.IO) {
        if (rules.isEmpty()) return@withContext emptyList()
        if (Build.VERSION.SDK_INT < 33) return@withContext rules.map { RuleOutcome(false, "UID firewall is not available on pre-T devices (requires Android 13)") }
        val taskKey = if (temporary) expectedForeground ?: ForegroundTaskProbe.query(context) else null
        if (temporary && taskKey.isNullOrBlank()) return@withContext rules.map { RuleOutcome(false, "Foreground task could not be confirmed") }
        val expectedTask = taskKey?.let {
            val user = if (AppKey.isSecondary(it)) AppKey.userIdOf(it) else context.applicationInfo.uid / AppIds.PER_USER_RANGE
            "$user:${AppKey.packageOf(it)}"
        }
        val mobileOnly = mobileOnlyKeys(context)
        val clearMetered = supportsMobileOnly(context) && context.getSharedPreferences(MainActivity.PREF_NAME, Context.MODE_PRIVATE)
            .contains(MainActivity.KEY_MOBILE_ONLY_APPS)
        val perCopy = MultiUserApps.isEnabled(context)
        val prepared = rules.map { (key, rule) ->
            prepare(context, key, rule, if (always) listOf(CHAIN_OEM_DENY_3)
                else chainsFor(mobileOnly, perCopy, clearMetered, key, if (temporary) RULE_DENY else rule), expectedUids[key])
        }
        val grouped = prepared.filterIsInstance<Prepared.Applicable>()
            .flatMap { it.rules }
            .groupBy { it.uid to it.chain }
        val batch = grouped.values.map { group -> group.first().copy(rule = FirewallOwnership.mergedRule(group.map { it.rule })) }
        if (batch.isEmpty()) return@withContext prepared.map { outcomeOf(it, emptyMap()) }
        val keys = prepared.filterIsInstance<Prepared.Applicable>().flatMap { app ->
            app.rules.map { (it.uid to it.chain) to app.key }
        }.groupBy({ it.first }, { it.second }).mapValues { it.value.toSet() }
        val applied = mutationLock.withLock {
            withContext(NonCancellable) {
                val outcomes = applyOwned(context, batch, keys, expectedTask)
                // A verified UID row is not effective protection if another writer disabled
                // the shared chain. Preserve the journal and return an unverified outcome.
                val requiresChain = batch.indices.any { index ->
                    batch[index].chain == CHAIN_OEM_DENY_3 && batch[index].rule == RULE_DENY && outcomes[index].success
                }
                val chainError = if (requiresChain) chainEnabledResult(context).let { FirewallRuleVerification.chainError(it, it) } else null
                outcomes.mapIndexed { index, outcome ->
                    if (chainError != null && outcome.success && batch[index].chain == CHAIN_OEM_DENY_3 && batch[index].rule == RULE_DENY)
                        RuleOutcome(false, chainError) else outcome
                }
            }
        }
        val resultPerTarget = batch.mapIndexed { index, rule ->
            (rule.uid to rule.chain) to applied.getOrElse(index) { RuleOutcome(false, NO_RESULT_ERROR) }
        }.toMap()
        prepared.map { item ->
            if (item is Prepared.Applicable && item.rules.any { requested ->
                    grouped.getValue(requested.uid to requested.chain).let { requested.rule != FirewallOwnership.mergedRule(it.map { value -> value.rule }) }
                }) RuleOutcome(false, "Shared UID has a conflicting deny policy; the UID remains blocked")
            else outcomeOf(item, resultPerTarget)
        }
    }

    // Compatibility wrapper only. Mutation callers use the outcome returned by their own operation.
    suspend fun setChainEnabled(context: Context, enabled: Boolean): Boolean {
        val result = setChainEnabledOutcome(context, enabled)
        lastError = result.error
        return result.success
    }

    internal suspend fun setChainEnabledOutcome(context: Context, enabled: Boolean): RuleOutcome = withContext(Dispatchers.IO) {
        mutationLock.withLock {
            withContext(NonCancellable) {
                try {
                    val journal = FirewallJournal(context)
                    if (!enabled) {
                        if (com.aistra.hail.firewall.privacy.PrivacyEnforcementCoordinator.trackedLockdownKeys(context).isNotEmpty())
                            return@withContext RuleOutcome(false, "Privacy lockdown still owns network protection; release it first")
                        val restored = restoreOwned(context, journal)
                        if (!restored.success) return@withContext restored
                    }
                    val snapshot = snapshot(context)
                    // Confirm the parsed bit using the privileged API before claiming ownership.
                    val chainState = FirewallBackendReply.chainState(backendCommand(context, "fw-chain-get"))
                    check(chainState == snapshot.enabled) {
                        "Firewall snapshot and chain readback disagree; retry after the system is stable [SNAPSHOT_CHAIN_MISMATCH]"
                    }
                    if (enabled) {
                        if (!snapshot.enabled) {
                            val foreign = snapshot.targets.filter { (uid, chain) ->
                                chain == CHAIN_OEM_DENY_3 && journal.records[uid to chain]?.accepts(RULE_DENY) != true
                            }
                            check(foreign.isEmpty()) { "OEM firewall chain contains rules owned by another firewall; activation was refused" }
                            journal.chainOwned = true
                            journal.save()
                            FirewallBackendReply.acknowledgement(
                                backendCommand(context, "$DAEMON_CHAIN_COMMAND 1"), "Firewall chain enable/readback"
                            )
                        }
                    } else {
                        // Never disable a chain with another writer's remaining rules.
                        if (journal.chainOwned && snapshot.enabled && snapshot.targets.none { it.second == CHAIN_OEM_DENY_3 }) {
                            FirewallBackendReply.acknowledgement(
                                backendCommand(context, "$DAEMON_CHAIN_COMMAND 0"), "Firewall chain restore/readback"
                            )
                        }
                        journal.chainOwned = false
                        journal.save()
                    }
                    OK
                } catch (cancelled: java.util.concurrent.CancellationException) {
                    throw cancelled
                } catch (failure: Exception) {
                    Log.w(TAG, "Firewall chain change refused", failure)
                    RuleOutcome(false, FirewallBackendReply.detail(failure))
                }
            }
        }
    }

    internal suspend fun chainEnabledResult(context: Context): Result<Boolean> =
        FirewallBackendReply.capture { FirewallBackendReply.chainState(backendCommand(context, "fw-chain-get")) }

    suspend fun chainEnabled(context: Context): Boolean? {
        val result = chainEnabledResult(context)
        lastError = result.exceptionOrNull()?.let(FirewallBackendReply::detail).orEmpty()
        return result.getOrNull()
    }

    fun hasRecoveryState(context: Context): Boolean = runCatching {
        FirewallJournal(context).let { it.chainOwned || it.records.isNotEmpty() }
    }.getOrDefault(true)

    /** Prove which unapplied requests can be cancelled without clearing any kernel rule.
     * Read the journal once for the batch. Shared UIDs, historical package identities,
     * legacy rows and unreadable stores must never be mistaken for absent ownership.
     */
    suspend fun unownedRequestKeys(context: Context, keys: Set<String>): Set<String> = withContext(Dispatchers.IO) {
        if (keys.isEmpty()) return@withContext emptySet()
        mutationLock.withLock {
            try {
                val records = FirewallJournal(context).records
                keys.filterTo(linkedSetOf()) { key ->
                    val identity = resolveUidState(context, key)
                    FirewallOwnership.hasOwnedRuleForKey(records, key,
                        (identity as? PackageUidResolution.Installed)?.uid,
                        identity == PackageUidResolution.NotInstalled) == false
                }
            } catch (cancelled: java.util.concurrent.CancellationException) {
                throw cancelled
            } catch (_: Exception) { emptySet() }
        }
    }

    /** Drop phantom requests only after exact-user absence and no old/shared UID ownership.
     * A transient lookup failure or reinstall never authorizes removing a live request.
     */
    internal suspend fun absentUnownedRequestKeys(context: Context, keys: Set<String>): Set<String> =
        withContext(Dispatchers.IO) {
            if (keys.isEmpty()) return@withContext emptySet()
            mutationLock.withLock {
                try {
                    val records = FirewallJournal(context).records
                    keys.filterTo(linkedSetOf()) { key ->
                        resolveUidState(context, key) == PackageUidResolution.NotInstalled &&
                            FirewallOwnership.hasOwnedRuleForKey(records, key, null, packageAbsent = true) == false
                    }
                } catch (cancelled: java.util.concurrent.CancellationException) { throw cancelled
                } catch (_: Exception) { emptySet() }
            }
        }

    data class JournalStatus(val recordCount: Int, val pendingCount: Int, val verifiedCount: Int,
        val manualCount: Int, val automaticCount: Int, val readable: Boolean, val savedBoot: Int? = null,
        val uniqueUidCount: Int? = null, val leasedCount: Int? = null)

    /** Export historical counts without creating/migrating/resetting any ownership evidence. */
    suspend fun savedJournalStatus(context: Context): JournalStatus = withContext(Dispatchers.IO) {
        mutationLock.withLock {
            try {
                val prefs = context.getSharedPreferences(MainActivity.PREF_NAME, Context.MODE_PRIVATE)
                val manual = com.aistra.hail.firewall.utils.ManualFirewallState.let {
                    it.requestedKeys(prefs) + it.verifiedKeys(prefs) + it.pendingBlocks(prefs) + it.pendingAllows(prefs)
                }
                val automatic = com.aistra.hail.firewall.utils.FreezeFirewall.tracked(context)
                val snapshot = FirewallJournal.peek(context)
                val records = snapshot?.records?.values.orEmpty()
                JournalStatus(records.size, records.count { it.pending != null }, records.count { it.pending == null },
                    records.count { it.keys.any(manual::contains) }, records.count { it.keys.any(automatic::contains) },
                    true, snapshot?.boot, snapshot?.records?.keys?.map { it.first }?.toSet()?.size ?: 0,
                    records.count { it.leased })
            } catch (cancelled: java.util.concurrent.CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                JournalStatus(-1, -1, -1, -1, -1, false)
            }
        }
    }

    /** Counts describe durable records, not a fresh claim that kernel enforcement is active. */
    suspend fun journalStatus(context: Context): JournalStatus = withContext(Dispatchers.IO) {
        mutationLock.withLock {
            try {
                val prefs = context.getSharedPreferences(MainActivity.PREF_NAME, Context.MODE_PRIVATE)
                val manual = com.aistra.hail.firewall.utils.ManualFirewallState.let {
                    it.requestedKeys(prefs) + it.verifiedKeys(prefs) + it.pendingBlocks(prefs) + it.pendingAllows(prefs)
                }
                val automatic = com.aistra.hail.firewall.utils.FreezeFirewall.tracked(context)
                val records = FirewallJournal(context).records.values
                JournalStatus(records.size, records.count { it.pending != null }, records.count { it.pending == null },
                    records.count { it.keys.any(manual::contains) }, records.count { it.keys.any(automatic::contains) }, true)
            } catch (cancelled: java.util.concurrent.CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                // An unreadable store never looks like an empty, safely removable journal.
                JournalStatus(-1, -1, -1, -1, -1, false)
            }
        }
    }

    /** Optional telemetry never binds a helper or delays policy behind a serialized command stream. */
    suspend fun helperDiagnostics(context: Context): Pair<String, String> {
        val backend = WorkingMode.of(context)
        if (backend != WorkingMode.SHIZUKU) {
            // ROOT/LADB share command locks with mutations. A detached timed-out read
            // would still delay the next real operation; skip this optional telemetry.
            return "UNKNOWN optional telemetry unavailable for ${backend.name}" to "UNKNOWN diagnostic read unavailable"
        }
        return try {
            val sample = diagnosticProbe.sample {
                // Peek only: optional diagnostics cannot trigger binding, helper
                // migration, root startup, or lease restoration before the action.
                val helper = ShizukuUserServiceManager.peek()
                    ?: return@sample "UNKNOWN helper not bound" to "UNKNOWN diagnostic read unavailable"
                val observedVersion = ShizukuUserServiceManager.protocolVersion(helper)
                val version = observedVersion?.toString() ?: "unknown"
                val retained = if (HelperMigrationPolicy.isKnownLegacy(observedVersion)) 1 else 0
                if (ShizukuUserServiceManager.supportsDiagnostics(helper))
                    (helper.firewallCapabilities + " helperVersion=$version retainedForRecovery=$retained") to helper.firewallVerificationMetrics
                else "UNKNOWN helperVersion=$version retainedForRecovery=$retained boundedReadback=unknown" to "UNKNOWN helper capabilities"
            }
            when (sample) {
                is DiagnosticSample.Value -> sample.value
                DiagnosticSample.Busy -> "UNKNOWN diagnostic read already pending" to "UNKNOWN diagnostic read unavailable"
                DiagnosticSample.TimedOut -> "UNKNOWN diagnostic read timed out" to "UNKNOWN diagnostic read unavailable"
            }
        } catch (cancelled: java.util.concurrent.CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            "UNKNOWN ${failure.javaClass.simpleName}" to "UNKNOWN diagnostic read unavailable"
        }
    }

    /** Foreground policy is evaluated for the UID group, never just one alias. */
    suspend fun foregroundGroup(context: Context, key: String): List<String> {
        val uid = resolveUidChecked(context, key) ?: return emptyList()
        return foregroundGroup(context, uid)
    }

    internal suspend fun foregroundGroup(context: Context, uid: Int): List<String> {
        val user = uid / AppIds.PER_USER_RANGE
        val localUser = context.applicationInfo.uid / AppIds.PER_USER_RANGE
        val names = if (user == localUser) context.packageManager.getPackagesForUid(uid)?.toList().orEmpty()
            else MultiUserApps.snapshot(context, requireFresh = true).uidToPackages[uid].orEmpty()
        return names.map { name -> if (user == localUser) name else AppKey.of(user, name) }
    }

    suspend fun canTemporarilyAllow(context: Context, key: String): Boolean {
        val prefs = context.getSharedPreferences(MainActivity.PREF_NAME, Context.MODE_PRIVATE)
        if (FirewallControlRequests.pending(prefs) != null) return false
        val selected = prefs.getStringSet(MainActivity.KEY_SELECTED_APPS, emptySet()).orEmpty()
        val mode = FirewallMode.fromName(prefs.getString(MainActivity.KEY_FIREWALL_MODE, null))
        val modes = FirewallTargets.parseAppModes(prefs.getString(MainActivity.KEY_APP_MODES, "{}"))
        val perCopy = MultiUserApps.isEnabled(context)
        val group = foregroundGroup(context, key)
        if (group.any { it in com.aistra.hail.firewall.utils.FreezeFirewall.owners(prefs) ||
                it in com.aistra.hail.firewall.privacy.PrivacyEnforcementCoordinator.trackedLockdownKeys(context) }) return false
        val policies = group.map { if (perCopy) it else AppKey.packageOf(it) }.filter { it in selected }
        return FirewallTargets.allowsForegroundForUid(mode, policies.map { modes[it] ?: FirewallTargets.APP_MODE_INHERIT })
    }

    private suspend fun readRuleResult(context: Context, uid: Int, chain: Int): Result<Int> =
        FirewallBackendReply.capture { FirewallBackendReply.rule(backendCommand(context, "fw-uid-get $chain:$uid")) }

    private data class Observations(val backend: WorkingMode, val checked: Boolean, val values: List<Result<Int>>,
        val binding: FirewallObservationFence.Epoch? = null) {
        fun current(context: Context): Boolean = WorkingMode.of(context) == backend &&
            (backend != WorkingMode.SHIZUKU ||
                FirewallObservationFence.sameEpoch(binding, ShizukuUserServiceManager.bindingEpoch()))
    }

    private suspend fun readRules(context: Context, rules: List<UidRule>): Observations {
        val mode = WorkingMode.of(context)
        return try {
            var binding: FirewallObservationFence.Epoch? = null
            val checked = when (mode) {
                WorkingMode.SHIZUKU -> ShizukuUserServiceManager.obtainForFirewall(context).let {
                    binding = checkNotNull(ShizukuUserServiceManager.bindingEpoch(it)) {
                        "Shizuku binding unavailable [UID_READBACK_UNAVAILABLE]"
                    }
                    ShizukuUserServiceManager.supportsUidBatches(it)
                }
                else -> {
                    val info = backendCommand(context, DaemonProtocol.INFO_COMMAND)
                    check(DaemonProtocol.isCurrent(info) || (mode == WorkingMode.ROOT && info.startsWith("Error (code 22): unsupported command"))) {
                        "Firewall helper capability could not be verified"
                    }
                    DaemonProtocol.supportsUidBatches(info)
                }
            }
            val values = if (!checked) rules.map { readRuleResult(context, it.uid, it.chain) }
            else rules.chunked(MAX_RULE_BATCH).flatMap { chunk ->
                val read = FirewallBackendReply.capture {
                    check(mode == WorkingMode.of(context) && (mode != WorkingMode.SHIZUKU ||
                        FirewallObservationFence.sameEpoch(binding, ShizukuUserServiceManager.bindingEpoch()))) {
                        "Backend changed during UID batch readback [UID_READBACK_UNAVAILABLE]"
                    }
                    backendCommand(context, "fw-uid-get-batch " + chunk.joinToString(",") { "${it.chain}:${it.uid}" })
                }
                if (read.isSuccess) FirewallRuleBatchReply.decode(read.getOrNull(), chunk.map { it.uid to it.chain })
                else chunk.map { Result.failure<Int>(checkNotNull(read.exceptionOrNull())) }
            }
            val observed = Observations(mode, checked, values, binding)
            if (observed.current(context)) observed else Observations(mode, false, rules.map {
                Result.failure<Int>(IllegalStateException("Backend changed during UID readback [UID_READBACK_UNAVAILABLE]"))
            }, binding)
        } catch (cancelled: java.util.concurrent.CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            Observations(mode, false, rules.map { Result.failure(failure) })
        }
    }

    suspend fun readRule(context: Context, uid: Int, chain: Int = CHAIN_OEM_DENY_3): Int? {
        val result = readRuleResult(context, uid, chain)
        lastError = result.exceptionOrNull()?.let(FirewallBackendReply::detail).orEmpty()
        return result.getOrNull()
    }

    private suspend fun snapshot(context: Context): FirewallBackendReply.Snapshot =
        FirewallBackendReply.snapshot(backendCommand(context, "fw-snapshot"))

    private suspend fun backendCommand(context: Context, command: String): String {
        val mode = WorkingMode.of(context)
        val stage = "${mode.name} ${command.substringBefore(' ')}"
        val response = try {
            when (mode) {
                WorkingMode.SHIZUKU -> {
                    check(Shizuku.pingBinder()) { "Shizuku is not running" }
                    check(Shizuku.checkSelfPermission() == android.content.pm.PackageManager.PERMISSION_GRANTED) {
                        "Shizuku permission is not granted"
                    }
                    val service = ShizukuUserServiceManager.obtainForFirewall(context)
                    val binding = checkNotNull(ShizukuUserServiceManager.bindingEpoch(service)) {
                        "Shizuku binding unavailable [UID_READBACK_UNAVAILABLE]"
                    }
                    val reply = when {
                        command == "fw-snapshot" -> ShizukuShellExecutor().readFirewallSnapshot(service)
                        command == "fw-chain-get" -> service.firewallChainState
                        command.startsWith("fw-uid-get ") -> command.substringAfter(' ').split(':').let {
                            val uid = it[1].toInt()
                            ShizukuUserServiceManager.describeUidReply(service, uid, service.getUidFirewallRule(it[0].toInt(), uid))
                        }
                        command.startsWith("fw-uid-get-batch ") -> command.substringAfter(' ').split(',').map { it.split(':') }.let { targets ->
                            service.getUidFirewallRules(targets.map { it[0].toInt() }.toIntArray(),
                                targets.map { it[1].toInt() }.toIntArray()).mapIndexed { index, reply ->
                                targets.getOrNull(index)?.get(1)?.toInt()?.let { uid ->
                                    ShizukuUserServiceManager.describeUidReply(service, uid, reply)
                                } ?: reply
                            }.joinToString(";")
                        }
                        command.startsWith("fw-package-uid ") -> command.substringAfter(' ').let {
                            service.resolvePackageUid(it.substringBefore(':').toInt(), it.substringAfter(':'))
                        }
                        command.startsWith("$DAEMON_CHAIN_COMMAND ") -> service.setFirewallChainEnabled(command.endsWith(" 1"))
                        else -> error("Unsupported firewall helper command")
                    }
                    val changeCode = if (command.startsWith("$DAEMON_CHAIN_COMMAND ")) "UID_WRITE_REPLY_UNCERTAIN"
                        else "UID_READBACK_UNAVAILABLE"
                    check(WorkingMode.of(context) == mode &&
                        FirewallObservationFence.sameEpoch(binding, ShizukuUserServiceManager.bindingEpoch(service))) {
                        "Shizuku binding changed during helper command [$changeCode]"
                    }
                    reply
                }
                WorkingMode.LADB -> PersistentDaemonManager(context).executeCommand(command)
                WorkingMode.ROOT -> RootUidFirewallSession.execute(extractHelperDex(context).absolutePath, command)
            }
        } catch (cancelled: java.util.concurrent.CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            throw IllegalStateException("$stage: ${failure.javaClass.simpleName}: ${FirewallBackendReply.detail(failure)}", failure)
        }
        return FirewallBackendReply.requireText(response, stage)
    }

    private suspend fun applyOwned(
        context: Context, batch: List<UidRule>, keys: Map<Pair<Int, Int>, Set<String>>, expectedTask: String?
    ): List<RuleOutcome> {
        val temporary = expectedTask != null
        return try {
            val journal = FirewallJournal(context)
            val outcomes = mutableMapOf<Pair<Int, Int>, RuleOutcome>()
            val pending = mutableListOf<UidRule>()
            val observations = readRules(context, batch)
            // Cache fresh identity checks only within this transaction. A shared UID
            // is not safe to mutate if an intended alias changed or became unavailable.
            val identities = mutableMapOf<String, Int?>()
            suspend fun currentUid(key: String): Int? {
                if (key !in identities) identities[key] = resolveUidChecked(context, key)
                return identities[key]
            }
            val previous = mutableMapOf<Pair<Int, Int>, FirewallOwnership.Record?>()
            for ((index, rule) in batch.withIndex()) {
                val target = rule.uid to rule.chain
                val read = observations.values[index]
                val observed = read.getOrNull()
                if (observed == null) {
                    outcomes[target] = RuleOutcome(false, FirewallBackendReply.detail(checkNotNull(read.exceptionOrNull())))
                    continue
                }
                val record = journal.records[target]
                val intended = keys[target].orEmpty()
                if (intended.isEmpty() || intended.any { !FirewallObservationFence.sameUid(rule.uid, currentUid(it)) }) {
                    outcomes[target] = RuleOutcome(false, "Installation identity changed before UID mutation [UID_UNRESOLVED]")
                    continue
                }
                // A named old row cannot be silently adopted by a completely different
                // installation reusing its UID. Known live siblings remain eligible.
                if (record != null && record.keys.isNotEmpty() &&
                    record.keys.none { FirewallObservationFence.sameUid(rule.uid, currentUid(it)) }) {
                    outcomes[target] = RuleOutcome(false, "Recorded UID ownership no longer matches an installed app [UID_RULE_CONFLICT]")
                    continue
                }
                val error = FirewallOwnership.error(record, observed, rule.rule)
                if (error != null) { outcomes[target] = RuleOutcome(false, error); continue }
                if (temporary && rule.rule != RULE_DEFAULT) { outcomes[target] = RuleOutcome(false, "Only allow rules may be leased"); continue }
                if (record == null && rule.rule == RULE_DEFAULT && !temporary) { outcomes[target] = OK; continue }
                previous[target] = record
                journal.records[target] = (record ?: FirewallOwnership.Record(observed, observed))
                    .copy(pending = rule.rule, leased = temporary || record?.leased == true, keys = record?.keys.orEmpty() + intended)
                pending += rule.copy(expected = observed)
            }
            journal.save() // Durable recovery data precedes every mutation.
            // A journal commit may suspend the transaction behind storage I/O.
            // Re-resolve intended identities before dispatch; only undispatched rows
            // can be rolled back to their prior journal record.
            identities.clear()
            val admitted = pending.filter { rule ->
                val target = rule.uid to rule.chain
                val original = previous[target]
                val stillValid = observations.current(context) &&
                    keys[target].orEmpty().all { FirewallObservationFence.sameUid(rule.uid, currentUid(it)) } &&
                    (original == null || original.keys.isEmpty() ||
                        original.keys.any { FirewallObservationFence.sameUid(rule.uid, currentUid(it)) })
                if (!stillValid) {
                    if (original == null) journal.records.remove(target) else journal.records[target] = original
                    outcomes[target] = RuleOutcome(false, if (observations.current(context))
                        "Installation identity changed before UID dispatch [UID_UNRESOLVED]"
                        else "Backend changed before UID dispatch [UID_READBACK_UNAVAILABLE]")
                }
                stillValid
            }
            if (admitted.size != pending.size) journal.save()
            val applied = dispatch(context, admitted, expectedTask, observations)
            admitted.forEachIndexed { index, rule ->
                val target = rule.uid to rule.chain
                val outcome = applied.getOrElse(index) { RuleOutcome(false, NO_RESULT_ERROR) }
                outcomes[target] = outcome
                if (outcome.success) journal.records[target] = journal.records.getValue(target).copy(last = rule.rule, pending = null, leased = temporary)
            }
            journal.save()
            batch.map { outcomes.getValue(it.uid to it.chain) }
        } catch (failure: Exception) {
            batch.map { RuleOutcome(false, failureText(failure)) }
        }
    }

    private suspend fun restoreOwned(context: Context, journal: FirewallJournal): RuleOutcome {
        var firstFailure: RuleOutcome? = null
        val restore = journal.records.map { (target, record) -> UidRule(target.first, record.baseline, target.second) }
        if (restore.isEmpty()) return OK
        val observations = readRules(context, restore)
        val pending = mutableListOf<UidRule>()
        for ((index, rule) in restore.withIndex()) {
            val target = rule.uid to rule.chain
            val record = journal.records.getValue(target)
            val read = observations.values[index]
            val observed = read.getOrNull()
            val conflict = if (observed == null) FirewallBackendReply.detail(checkNotNull(read.exceptionOrNull()))
                else FirewallOwnership.error(record, observed, record.baseline)
            if (conflict != null) {
                if (firstFailure == null) firstFailure = RuleOutcome(false, "Could not safely restore UID; recovery record retained: $conflict")
                continue
            }
            journal.records[target] = record.copy(pending = record.baseline)
            pending += rule.copy(expected = observed)
        }
        journal.save()
        // Idempotent targets are still dispatched to cancel helper-side foreground leases.
        val results = dispatch(context, pending, observations = observations)
        pending.forEachIndexed { index, rule ->
            val result = results.getOrNull(index)
            if (result?.success == true) journal.records.remove(rule.uid to rule.chain)
            else if (firstFailure == null) firstFailure = RuleOutcome(false, result?.error ?: NO_RESULT_ERROR)
        }
        journal.save()
        return firstFailure ?: OK
    }

    fun requiresUidPath(context: Context, key: String): Boolean {
        val uid = resolveUid(context, key) ?: return false
        return !AppIds.isImplicitlyBlockable(uid)
    }

    fun supportsMobileOnly(context: Context): Boolean =
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU

    fun mobileOnlyKeys(context: Context): Set<String> {
        if (!supportsMobileOnly(context)) return emptySet()
        return context.getSharedPreferences(MainActivity.PREF_NAME, Context.MODE_PRIVATE)
            .getStringSet(MainActivity.KEY_MOBILE_ONLY_APPS, emptySet()).orEmpty()
    }

    private fun chainsFor(mobileOnly: Set<String>, perCopy: Boolean, clearMetered: Boolean, key: String, rule: Int): List<Int> = when {
        rule == RULE_DEFAULT && clearMetered -> listOf(CHAIN_OEM_DENY_3, CHAIN_METERED_DENY_ADMIN)
        FirewallTargets.isMobileOnly(mobileOnly, key, perCopy) -> listOf(CHAIN_METERED_DENY_ADMIN)
        else -> listOf(CHAIN_OEM_DENY_3)
    }

    fun isBlockableKey(context: Context, key: String): Boolean {
        val uid = resolveUid(context, key) ?: return true
        return AppIds.isBlockable(uid)
    }

    private suspend fun prepare(context: Context, key: String, rule: Int, chains: List<Int>, expectedUid: Int? = null): Prepared {
        val uid = when (val identity = resolveUidState(context, key)) {
            is PackageUidResolution.Installed -> identity.uid
            PackageUidResolution.NotInstalled -> return Prepared.Skipped(RuleOutcome(false,
                "Package is not installed for the requested Android user [PACKAGE_NOT_INSTALLED]"))
            PackageUidResolution.Unavailable -> return Prepared.Skipped(RuleOutcome(false,
                "Exact-user package UID lookup is unavailable; pending request retained [PACKAGE_STATE_UNAVAILABLE]"))
        }
        if (expectedUid != null && uid != expectedUid)
            return Prepared.Skipped(RuleOutcome(false, "Installation identity changed; the replacement app was not changed [UID_UNRESOLVED]"))
        if (rule == RULE_DENY) {
            if (uid == context.applicationInfo.uid) {
                return Prepared.Skipped(RuleOutcome(false, "Hail's own UID cannot be firewalled [UID_NOT_BLOCKABLE]"))
            }
            val mode = FirewallMode.fromName(context.getSharedPreferences(MainActivity.PREF_NAME, Context.MODE_PRIVATE)
                .getString(MainActivity.KEY_FIREWALL_MODE, null))
            if (mode == FirewallMode.WHITELIST && !AppIds.isImplicitlyBlockable(uid)) {
                return Prepared.Skipped(RuleOutcome(false, "System UID is excluded from automatic whitelist blocking [UID_NOT_BLOCKABLE]"))
            }
            // A package name alone cannot establish that a shared UID is safe to block.
            // Validate aliases of the same UID that will receive this rule. Resolving the
            // package again adds a lookup and can refer to a different UID after reinstall.
            val aliases = foregroundGroup(context, uid).map { AppKey.packageOf(it) }
            if (AppIds.isSystemUid(uid) && (aliases.isEmpty() || AppKey.packageOf(key) !in aliases)) {
                return Prepared.Skipped(RuleOutcome(false, "System UID package group could not be verified [PACKAGE_STATE_UNAVAILABLE]"))
            }
            if ((aliases + AppKey.packageOf(key)).any {
                    it == context.packageName || ShizukuPackageResolver.isShizukuPackage(context, it)
                }) {
                return Prepared.Skipped(RuleOutcome(false, "UID shares Hail or its Shizuku backend [UID_NOT_BLOCKABLE]"))
            }
        }
        if (AppIds.isBlockable(uid)) return Prepared.Applicable(key, chains.map { UidRule(uid, rule, it) })
        if (rule == RULE_DEFAULT) return Prepared.Skipped(OK)
        return Prepared.Skipped(RuleOutcome(false, systemAppError(key, uid)))
    }

    private fun outcomeOf(prepared: Prepared, results: Map<Pair<Int, Int>, RuleOutcome>): RuleOutcome = when (prepared) {
        is Prepared.Skipped -> prepared.outcome
        is Prepared.Applicable -> prepared.rules
            .map { results[it.uid to it.chain] ?: RuleOutcome(false, NO_RESULT_ERROR) }
            .firstOrNull { !it.success } ?: OK
    }

    private fun systemAppError(key: String, uid: Int): String =
        "Can't set firewall rule for system app $key with appId ${AppIds.appIdOf(uid)} [UID_NOT_BLOCKABLE]"

    private data class ForegroundLease(val task: String, val expiresAt: Long)

    private suspend fun dispatch(context: Context, batch: List<UidRule>, expectedTask: String? = null,
        observations: Observations): List<RuleOutcome> {
        if (batch.isEmpty()) return emptyList()
        if (!observations.current(context)) return batch.map {
            RuleOutcome(false, "Firewall backend changed after preflight [UID_READBACK_UNAVAILABLE]")
        }
        val lease = expectedTask?.let { ForegroundLease(it, SystemClock.elapsedRealtime() + 10_000L) }
        val prefs = context.getSharedPreferences(MainActivity.PREF_NAME, Context.MODE_PRIVATE)
        return when (WorkingMode.fromName(prefs.getString(MainActivity.KEY_WORKING_MODE, null))) {
            WorkingMode.SHIZUKU -> applyViaShizuku(context, batch, lease, observations)
            WorkingMode.LADB -> applyViaDaemon(context, batch, lease, observations.checked)
            WorkingMode.ROOT -> applyViaRoot(context, batch, lease, observations.checked)
        }
    }

    fun resolveUid(context: Context, key: String): Int? {
        if (!AppKey.isSecondary(key)) return uidOf(context, key)
        MultiUserApps.cachedUid(context, key)?.let { return it }
        // Never invent a UID for a profile where the package might not be installed.
        return null
    }

    suspend fun resolveUidChecked(context: Context, key: String): Int? =
        (resolveUidState(context, key) as? PackageUidResolution.Installed)?.uid

    internal suspend fun resolveUidState(context: Context, key: String): PackageUidResolution {
        val user = if (AppKey.isSecondary(key)) AppKey.userIdOf(key)
            else context.applicationInfo.uid / AppIds.PER_USER_RANGE
        if (!AppKey.isSecondary(key)) {
            try {
                // Query the current package manager on every transaction. Retained
                // metadata and a cached UID cannot establish current installation.
                val info = context.packageManager.getApplicationInfo(AppKey.packageOf(key),
                    android.content.pm.PackageManager.MATCH_DISABLED_COMPONENTS or
                        android.content.pm.PackageManager.MATCH_DISABLED_UNTIL_USED_COMPONENTS)
                if (info.flags and android.content.pm.ApplicationInfo.FLAG_INSTALLED != 0 &&
                    info.uid >= 0 && info.uid / AppIds.PER_USER_RANGE == user)
                    return PackageUidResolution.Installed(info.uid)
            } catch (cancelled: java.util.concurrent.CancellationException) { throw cancelled
            } catch (_: Exception) {
                // Package visibility and transient binder errors are not proof of
                // uninstall. The already-authorized backend confirms exact user.
            }
        }
        val reply = FirewallBackendReply.capture {
            backendCommand(context, "fw-package-uid $user:${AppKey.packageOf(key)}")
        }.getOrNull()
        return PackageUidResolution.fromReply(reply, user)
    }

    private fun uidOf(context: Context, packageName: String): Int? = try {
        context.packageManager.getApplicationInfo(
            packageName,
            android.content.pm.PackageManager.MATCH_DISABLED_COMPONENTS or
                android.content.pm.PackageManager.MATCH_DISABLED_UNTIL_USED_COMPONENTS
        ).uid
    } catch (_: Exception) {
        null
    }

    suspend fun shizukuBatchReady(): Boolean = withContext(Dispatchers.IO) {
        runCatching { Shizuku.pingBinder() && ShizukuUserServiceManager.obtain() != null }
            .getOrDefault(false)
    }

    private suspend fun applyViaShizuku(context: Context, rules: List<UidRule>, lease: ForegroundLease?, observations: Observations): List<RuleOutcome> {
        return try {
            if (!Shizuku.pingBinder()) return rules.map { RuleOutcome(false, "Shizuku is not running") }
            val service = ShizukuUserServiceManager.obtainForFirewall(context)
            fun bindingCurrent(): Boolean = observations.current(context) &&
                FirewallObservationFence.sameEpoch(observations.binding, ShizukuUserServiceManager.bindingEpoch(service))
            if (!bindingCurrent()) return rules.map {
                RuleOutcome(false, "Shizuku helper changed before UID dispatch [UID_READBACK_UNAVAILABLE]")
            }
            if (observations.checked && lease == null) {
                check(ShizukuUserServiceManager.supportsUidBatches(service)) { "Firewall helper changed after preflight" }
                val results = ArrayList<RuleOutcome>(rules.size)
                for (chunk in rules.chunked(MAX_RULE_BATCH)) {
                    if (!bindingCurrent()) {
                        repeat(rules.size - results.size) {
                            results += RuleOutcome(false, "Shizuku helper changed before UID dispatch [UID_READBACK_UNAVAILABLE]")
                        }
                        break
                    }
                    val reply = try {
                        service.setUidFirewallRulesChecked(chunk.map { it.chain }.toIntArray(), chunk.map { it.uid }.toIntArray(),
                            chunk.map { checkNotNull(it.expected) }.toIntArray(), chunk.map { it.rule }.toIntArray())
                            .mapIndexed { index, reply -> chunk.getOrNull(index)?.let {
                                ShizukuUserServiceManager.describeUidReply(service, it.uid, reply)
                            } ?: reply }.joinToString(";")
                    } catch (failure: Exception) {
                        repeat(rules.size - results.size) {
                            results += RuleOutcome(false, "Shizuku mutation reply unavailable; verify state before retrying [SHIZUKU_REPLY_UNCERTAIN]: ${failureText(failure)}")
                        }
                        break
                    }
                    val outcomes = if (bindingCurrent()) parseCheckedResponse(reply, chunk) else chunk.map {
                        RuleOutcome(false, "Shizuku helper changed during UID dispatch [SHIZUKU_REPLY_UNCERTAIN]")
                    }
                    results += outcomes
                    if (outcomes.any { uncertainOutcome(it.error) }) {
                        repeat(rules.size - results.size) { results += RuleOutcome(false, "Earlier UID batch outcome is uncertain [UID_BATCH_REPLY_UNCERTAIN]") }
                        break
                    }
                }
                return results
            }
            val outcomes = HashMap<UidRule, RuleOutcome>(rules.size)
            var interrupted = false
            rules.groupBy { it.chain }.flatMap { (chain, group) -> group.chunked(MAX_RULE_BATCH).map { chain to it } }.forEach { (chain, group) ->
                if (interrupted || !bindingCurrent()) {
                    group.forEach { outcomes[it] = RuleOutcome(false, "Shizuku helper changed or prior dispatch is uncertain [SHIZUKU_REPLY_UNCERTAIN]") }
                    interrupted = true
                    return@forEach
                }
                val uids = IntArray(group.size) { group[it].uid }
                val values = IntArray(group.size) { group[it].rule }
                val errors = if (lease != null) service.setForegroundUidLeases(chain, uids, lease.task, lease.expiresAt)
                    else service.setUidFirewallRules(chain, uids, values)
                if (!bindingCurrent() || errors.size != group.size) interrupted = true
                group.forEachIndexed { index, rule ->
                    outcomes[rule] = when {
                        interrupted -> RuleOutcome(false, "Shizuku UID reply is uncertain [SHIZUKU_REPLY_UNCERTAIN]")
                        errors[index].isNullOrBlank() -> OK
                        else -> RuleOutcome(false, errors[index])
                    }
                }
                if (group.any { uncertainOutcome(outcomes.getValue(it).error) }) interrupted = true
            }
            rules.map { outcomes.getValue(it) }
        } catch (t: Throwable) {
            Log.w(TAG, "Per-uid rules via Shizuku failed", t)
            rules.map { RuleOutcome(false, failureText(t)) }
        }
    }

    private suspend fun applyViaDaemon(context: Context, rules: List<UidRule>, lease: ForegroundLease?, checked: Boolean): List<RuleOutcome> {
        return try {
            val manager = PersistentDaemonManager(context)
            applyBatched(rules, "Daemon", lease, checked) { manager.executeCommand(it) }
        } catch (t: Throwable) {
            Log.w(TAG, "Per-uid rules via daemon failed", t)
            rules.map { RuleOutcome(false, failureText(t)) }
        }
    }

    private suspend fun applyViaRoot(context: Context, rules: List<UidRule>, lease: ForegroundLease?, checked: Boolean): List<RuleOutcome> {
        return try {
            val dex = extractHelperDex(context)
            applyBatched(rules, "Root", lease, checked) { RootUidFirewallSession.execute(dex.absolutePath, it) }
        } catch (t: Throwable) {
            Log.w(TAG, "Per-uid rules via root failed", t)
            rules.map { RuleOutcome(false, failureText(t)) }
        }
    }

    private fun failureText(t: Throwable): String = t.message?.takeIf { it.isNotBlank() } ?: t.toString()

    fun extractHelperDex(context: Context): File {
        val info = context.applicationInfo
        val sources = listOf(info.sourceDir) + info.splitSourceDirs.orEmpty()
        val identity = sources.joinToString("|") { path ->
            val apk = File(path)
            "$path:${apk.length()}:${apk.lastModified()}"
        }
        return HelperDexCache.resolve(context.filesDir, identity) {
            context.assets.open(DAEMON_ASSET_NAME).use { it.readBytes() }
        }
    }

    private suspend fun applyBatched(
        rules: List<UidRule>,
        backend: String,
        lease: ForegroundLease?,
        checked: Boolean,
        send: suspend (String) -> String?
    ): List<RuleOutcome> {
        val results = ArrayList<RuleOutcome>(rules.size)
        for (chunk in chunkRules(rules)) {
            val command = if (lease != null) "fw-uid-lease ${lease.task}|${lease.expiresAt}|${encode(chunk)}"
                else if (checked) "fw-uid-checked " + chunk.joinToString(",") { "${it.chain}:${it.uid}:${checkNotNull(it.expected)}:${it.rule}" }
                else "$DAEMON_BATCH_COMMAND ${encode(chunk)}"
            val response = send(command)
            if ((backend == "Root" && RootCommandExchange.isUncertain(response)) ||
                (backend == "Daemon" && DaemonProtocol.isUncertain(response))) {
                // All records were journaled before dispatch; do not issue remaining writes
                // while an earlier operation has an unknown outcome.
                val detail = response ?: "$backend helper outcome unavailable"
                repeat(rules.size - results.size) { results += RuleOutcome(false, detail) }
                break
            }
            val outcomes = if (checked && lease == null) parseCheckedResponse(response, chunk) else parseBatchResponse(response, chunk, backend)
            results += outcomes
            if (outcomes.any { uncertainOutcome(it.error) }) {
                repeat(rules.size - results.size) { results += RuleOutcome(false, "Earlier UID batch outcome is uncertain [UID_BATCH_REPLY_UNCERTAIN]") }
                break
            }
        }
        return results
    }

    private fun chunkRules(rules: List<UidRule>): List<List<UidRule>> {
        // Leave room for a foreground task identity and its absolute lease deadline.
        val budget = MAX_BATCH_COMMAND_LENGTH - DAEMON_BATCH_COMMAND.length - 1 - 512
        val chunks = mutableListOf<List<UidRule>>()
        var current = mutableListOf<UidRule>()
        var length = 0
        for (rule in rules) {
            val encoded = encode(rule).length
            val added = if (current.isEmpty()) encoded else encoded + 1
            if (current.isNotEmpty() && (length + added > budget || current.size >= MAX_RULE_BATCH)) {
                chunks += current
                current = mutableListOf()
                length = encoded
            } else {
                length += added
            }
            current += rule
        }
        if (current.isNotEmpty()) chunks += current
        return chunks
    }

    private fun encode(rule: UidRule): String =
        if (rule.chain == CHAIN_OEM_DENY_3) "${rule.uid}:${rule.rule}" else "${rule.uid}:${rule.rule}:${rule.chain}"

    private fun encode(rules: List<UidRule>): String = rules.joinToString(",") { encode(it) }

    private fun parseCheckedResponse(response: String?, rules: List<UidRule>): List<RuleOutcome> =
        FirewallRuleBatchReply.decode(response, rules.map { it.uid to it.chain }).mapIndexed { index, result ->
            if (result.getOrNull() == rules[index].rule) OK
            else RuleOutcome(false, result.exceptionOrNull()?.let(::failureText) ?: "UID batch verified a different rule")
        }

    private fun uncertainOutcome(error: String): Boolean = error.contains("[UID_BATCH_REPLY_UNCERTAIN]") ||
        error.contains("[UID_RULE_UNCERTAIN]") || error.contains("[SHIZUKU_REPLY_UNCERTAIN]")

    private fun parseBatchResponse(
        response: String?,
        rules: List<UidRule>,
        backend: String
    ): List<RuleOutcome> {
        val entries = response?.trim()?.split(';').orEmpty()
        val results = rules.mapIndexed { index, rule ->
            val entry = entries.getOrNull(index)?.trim()
            when {
                entry == "OK ${rule.uid} ${rule.rule}" -> OK
                entry.isNullOrEmpty() -> RuleOutcome(false, "$backend helper returned no result")
                entry.contains(OUTDATED_HELPER_ERROR) -> RuleOutcome(false, "$backend helper is outdated, restart it to apply mobile data rules")
                else -> RuleOutcome(false, entry)
            }
        }
        if (results.any { !it.success }) {
            Log.w(TAG, "$backend rejected ${results.count { !it.success }} per-uid rules")
        }
        return results
    }

    private data class UidRule(val uid: Int, val rule: Int, val chain: Int, val expected: Int? = null)

    private sealed interface Prepared {
        data class Applicable(val key: String, val rules: List<UidRule>) : Prepared
        data class Skipped(val outcome: RuleOutcome) : Prepared
    }
}
