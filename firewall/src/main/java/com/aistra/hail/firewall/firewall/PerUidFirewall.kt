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
import com.aistra.hail.firewall.shizuku.ShizukuShellExecutor
import com.aistra.hail.firewall.ui.MainActivity
import com.aistra.hail.firewall.utils.AppIds
import com.aistra.hail.firewall.utils.AppKey
import com.aistra.hail.firewall.utils.MultiUserApps
import com.aistra.hail.firewall.utils.ShizukuPackageResolver
import java.io.File
import kotlinx.coroutines.Dispatchers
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
    // Keep in sync with SystemDaemon.MAX_COMMAND_LENGTH.
    private const val MAX_BATCH_COMMAND_LENGTH = 4096
    private const val DAEMON_ASSET_NAME = "daemon.bin"
    // Cache identity follows the bundled DEX content, not library version metadata.

    const val UNRESOLVED_UID_ERROR = "unresolved-uid"
    private const val NO_RESULT_ERROR = "helper returned no result"
    private const val OUTDATED_HELPER_ERROR = "invalid uid rule"

    data class RuleOutcome(val success: Boolean, val error: String)

    private val OK = RuleOutcome(true, "")
    private val UNRESOLVED = RuleOutcome(false, UNRESOLVED_UID_ERROR)
    private val mutationLock = Mutex()
    internal suspend fun <T> withMutationLock(block: suspend () -> T): T = mutationLock.withLock { block() }
    @Volatile var lastError: String = ""
        private set

    suspend fun setRules(context: Context, rules: List<Pair<String, Int>>): List<RuleOutcome> =
        setRulesInternal(context, rules, temporary = false)

    suspend fun setForegroundRules(context: Context, rules: List<Pair<String, Int>>, expectedForeground: String? = null): List<RuleOutcome> =
        setRulesInternal(context, rules, temporary = true, expectedForeground = expectedForeground)

    private suspend fun setRulesInternal(context: Context, rules: List<Pair<String, Int>>, temporary: Boolean,
        expectedForeground: String? = null): List<RuleOutcome> = withContext(Dispatchers.IO) {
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
            prepare(context, key, rule, chainsFor(mobileOnly, perCopy, clearMetered, key, if (temporary) RULE_DENY else rule))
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
            withContext(NonCancellable) { applyOwned(context, batch, keys, expectedTask) }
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

    /** Foreground policy is evaluated for the UID group, never just one alias. */
    suspend fun foregroundGroup(context: Context, key: String): List<String> {
        val uid = resolveUidChecked(context, key) ?: return emptyList()
        val user = uid / AppIds.PER_USER_RANGE
        val localUser = context.applicationInfo.uid / AppIds.PER_USER_RANGE
        val names = if (user == localUser) context.packageManager.getPackagesForUid(uid)?.toList().orEmpty()
            else MultiUserApps.snapshot(context).apps.filter { it.uid == uid }.map { it.packageName }
        return names.map { name -> if (user == localUser) name else AppKey.of(user, name) }
    }

    suspend fun canTemporarilyAllow(context: Context, key: String): Boolean {
        val prefs = context.getSharedPreferences(MainActivity.PREF_NAME, Context.MODE_PRIVATE)
        val selected = prefs.getStringSet(MainActivity.KEY_SELECTED_APPS, emptySet()).orEmpty()
        val mode = FirewallMode.fromName(prefs.getString(MainActivity.KEY_FIREWALL_MODE, null))
        val modes = FirewallTargets.parseAppModes(prefs.getString(MainActivity.KEY_APP_MODES, "{}"))
        val perCopy = MultiUserApps.isEnabled(context)
        val group = foregroundGroup(context, key)
        if (group.any { it in com.aistra.hail.firewall.utils.FreezeFirewall.owners(prefs) }) return false
        val policies = group.map { if (perCopy) it else AppKey.packageOf(it) }.filter { it in selected }
        return FirewallTargets.allowsForegroundForUid(mode, policies.map { modes[it] ?: FirewallTargets.APP_MODE_INHERIT })
    }

    private suspend fun readRuleResult(context: Context, uid: Int, chain: Int): Result<Int> =
        FirewallBackendReply.capture { FirewallBackendReply.rule(backendCommand(context, "fw-uid-get $chain:$uid")) }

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
                    when {
                        command == "fw-snapshot" -> ShizukuShellExecutor().readFirewallSnapshot(service)
                        command == "fw-chain-get" -> service.firewallChainState
                        command.startsWith("fw-uid-get ") -> command.substringAfter(' ').split(':').let {
                            service.getUidFirewallRule(it[0].toInt(), it[1].toInt())
                        }
                        command.startsWith("fw-package-uid ") -> command.substringAfter(' ').let {
                            service.resolvePackageUid(it.substringBefore(':').toInt(), it.substringAfter(':'))
                        }
                        command.startsWith("$DAEMON_CHAIN_COMMAND ") -> service.setFirewallChainEnabled(command.endsWith(" 1"))
                        else -> error("Unsupported firewall helper command")
                    }
                }
                WorkingMode.LADB -> PersistentDaemonManager(context).executeCommand(command)
                WorkingMode.ROOT -> RootUidFirewallSession.execute(extractHelperDex(context).absolutePath, command)
                WorkingMode.VPN -> error("VPN does not use the privileged UID firewall")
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
            for (rule in batch) {
                val target = rule.uid to rule.chain
                val read = readRuleResult(context, rule.uid, rule.chain)
                val observed = read.getOrNull()
                if (observed == null) {
                    outcomes[target] = RuleOutcome(false, FirewallBackendReply.detail(checkNotNull(read.exceptionOrNull())))
                    continue
                }
                val record = journal.records[target]
                val error = FirewallOwnership.error(record, observed, rule.rule)
                if (error != null) { outcomes[target] = RuleOutcome(false, error); continue }
                if (temporary && rule.rule != RULE_DEFAULT) { outcomes[target] = RuleOutcome(false, "Only allow rules may be leased"); continue }
                if (record == null && rule.rule == RULE_DEFAULT && !temporary) { outcomes[target] = OK; continue }
                journal.records[target] = (record ?: FirewallOwnership.Record(observed, observed))
                    .copy(pending = rule.rule, leased = temporary || record?.leased == true, keys = record?.keys.orEmpty() + keys[target].orEmpty())
                pending += rule
            }
            journal.save() // Durable recovery data precedes every mutation.
            val applied = dispatch(context, pending, expectedTask)
            pending.forEachIndexed { index, rule ->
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
        for ((target, record) in journal.records.toMap()) {
            val read = readRuleResult(context, target.first, target.second)
            val observed = read.getOrNull()
            val conflict = if (observed == null) FirewallBackendReply.detail(checkNotNull(read.exceptionOrNull()))
                else FirewallOwnership.error(record, observed, record.baseline)
            if (conflict != null) {
                if (firstFailure == null) firstFailure = RuleOutcome(false, "Could not safely restore UID; recovery record retained: $conflict")
                continue
            }
            journal.records[target] = record.copy(pending = record.baseline)
            journal.save()
            // Dispatch even if already default, to cancel a helper-side foreground lease.
            val result = dispatch(context, listOf(UidRule(target.first, record.baseline, target.second))).singleOrNull()
            if (result?.success == true) journal.records.remove(target)
            else if (firstFailure == null) firstFailure = RuleOutcome(false, result?.error ?: NO_RESULT_ERROR)
            journal.save()
        }
        return firstFailure ?: OK
    }

    fun requiresUidPath(context: Context, key: String): Boolean {
        val uid = resolveUid(context, key) ?: return false
        return !AppIds.isImplicitlyBlockable(uid)
    }

    fun supportsMobileOnly(context: Context): Boolean =
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU || WorkingMode.of(context) == WorkingMode.VPN

    fun mobileOnlyKeys(context: Context): Set<String> {
        if (!supportsMobileOnly(context)) return emptySet()
        return context.getSharedPreferences(MainActivity.PREF_NAME, Context.MODE_PRIVATE)
            .getStringSet(MainActivity.KEY_MOBILE_ONLY_APPS, emptySet()).orEmpty()
    }

    fun wifiOnlyKeys(context: Context): Set<String> {
        if (WorkingMode.of(context) != WorkingMode.VPN) return emptySet()
        return context.getSharedPreferences(MainActivity.PREF_NAME, Context.MODE_PRIVATE)
            .getStringSet(MainActivity.KEY_WIFI_ONLY_APPS, emptySet()).orEmpty()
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

    private suspend fun prepare(context: Context, key: String, rule: Int, chains: List<Int>): Prepared {
        val uid = resolveUidChecked(context, key) ?: return Prepared.Skipped(UNRESOLVED)
        if (rule == RULE_DENY) {
            if (uid == context.applicationInfo.uid) {
                return Prepared.Skipped(RuleOutcome(false, "Hail's own UID cannot be firewalled"))
            }
            val mode = FirewallMode.fromName(context.getSharedPreferences(MainActivity.PREF_NAME, Context.MODE_PRIVATE)
                .getString(MainActivity.KEY_FIREWALL_MODE, null))
            if (mode == FirewallMode.WHITELIST && !AppIds.isImplicitlyBlockable(uid)) {
                return Prepared.Skipped(RuleOutcome(false, "System UID is excluded from automatic whitelist blocking"))
            }
            // A package name alone cannot establish that a shared UID is safe to block.
            val aliases = foregroundGroup(context, key).map { AppKey.packageOf(it) }
            if (AppIds.isSystemUid(uid) && (aliases.isEmpty() || AppKey.packageOf(key) !in aliases)) {
                return Prepared.Skipped(RuleOutcome(false, "System UID package group could not be verified"))
            }
            if ((aliases + AppKey.packageOf(key)).any {
                    it == context.packageName || ShizukuPackageResolver.isShizukuPackage(context, it)
                }) {
                return Prepared.Skipped(RuleOutcome(false, "UID shares Hail or its Shizuku backend"))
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
        "Can't set firewall rule for system app $key with appId ${AppIds.appIdOf(uid)}"

    private data class ForegroundLease(val task: String, val expiresAt: Long)

    private suspend fun dispatch(context: Context, batch: List<UidRule>, expectedTask: String? = null): List<RuleOutcome> {
        val lease = expectedTask?.let { ForegroundLease(it, SystemClock.elapsedRealtime() + 10_000L) }
        val prefs = context.getSharedPreferences(MainActivity.PREF_NAME, Context.MODE_PRIVATE)
        return when (WorkingMode.fromName(prefs.getString(MainActivity.KEY_WORKING_MODE, null))) {
            WorkingMode.SHIZUKU -> applyViaShizuku(context, batch, lease)
            WorkingMode.LADB -> applyViaDaemon(context, batch, lease)
            WorkingMode.ROOT -> applyViaRoot(context, batch, lease)
            WorkingMode.VPN -> batch.map { RuleOutcome(false, "VPN rules must use the VPN backend") }
        }
    }

    fun resolveUid(context: Context, key: String): Int? {
        if (!AppKey.isSecondary(key)) return uidOf(context, key)
        MultiUserApps.cachedUid(context, key)?.let { return it }
        // Never invent a UID for a profile where the package might not be installed.
        return null
    }

    suspend fun resolveUidChecked(context: Context, key: String): Int? {
        if (!AppKey.isSecondary(key)) return uidOf(context, key)
        val user = AppKey.userIdOf(key)
        val value = FirewallBackendReply.capture {
            backendCommand(context, "fw-package-uid $user:${AppKey.packageOf(key)}").toIntOrNull()
        }.getOrNull()
        return value?.takeIf { it >= 0 && it / AppIds.PER_USER_RANGE == user }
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

    private suspend fun applyViaShizuku(context: Context, rules: List<UidRule>, lease: ForegroundLease?): List<RuleOutcome> {
        return try {
            if (!Shizuku.pingBinder()) return rules.map { RuleOutcome(false, "Shizuku is not running") }
            val service = ShizukuUserServiceManager.obtainForFirewall(context)
            val outcomes = HashMap<UidRule, RuleOutcome>(rules.size)
            rules.groupBy { it.chain }.forEach { (chain, group) ->
                val uids = IntArray(group.size) { group[it].uid }
                val values = IntArray(group.size) { group[it].rule }
                val errors = if (lease != null) service.setForegroundUidLeases(chain, uids, lease.task, lease.expiresAt)
                    else service.setUidFirewallRules(chain, uids, values)
                group.forEachIndexed { index, rule ->
                    outcomes[rule] = when {
                        index >= errors.size -> RuleOutcome(false, NO_RESULT_ERROR)
                        errors[index].isNullOrBlank() -> OK
                        else -> RuleOutcome(false, errors[index])
                    }
                }
            }
            rules.map { outcomes.getValue(it) }
        } catch (t: Throwable) {
            Log.w(TAG, "Per-uid rules via Shizuku failed", t)
            rules.map { RuleOutcome(false, failureText(t)) }
        }
    }

    private suspend fun applyViaDaemon(context: Context, rules: List<UidRule>, lease: ForegroundLease?): List<RuleOutcome> {
        return try {
            val manager = PersistentDaemonManager(context)
            applyBatched(rules, "Daemon", lease) { manager.executeCommand(it) }
        } catch (t: Throwable) {
            Log.w(TAG, "Per-uid rules via daemon failed", t)
            rules.map { RuleOutcome(false, failureText(t)) }
        }
    }

    private suspend fun applyViaRoot(context: Context, rules: List<UidRule>, lease: ForegroundLease?): List<RuleOutcome> {
        return try {
            val dex = extractHelperDex(context)
            applyBatched(rules, "Root", lease) { RootUidFirewallSession.execute(dex.absolutePath, it) }
        } catch (t: Throwable) {
            Log.w(TAG, "Per-uid rules via root failed", t)
            rules.map { RuleOutcome(false, failureText(t)) }
        }
    }

    private fun failureText(t: Throwable): String = t.message?.takeIf { it.isNotBlank() } ?: t.toString()

    fun extractHelperDex(context: Context): File =
        HelperDexCache.install(context.filesDir, context.assets.open(DAEMON_ASSET_NAME).use { it.readBytes() })

    private suspend fun applyBatched(
        rules: List<UidRule>,
        backend: String,
        lease: ForegroundLease?,
        send: suspend (String) -> String?
    ): List<RuleOutcome> {
        val results = ArrayList<RuleOutcome>(rules.size)
        for (chunk in chunkRules(rules)) {
            val command = if (lease != null) "fw-uid-lease ${lease.task}|${lease.expiresAt}|${encode(chunk)}"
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
            results += parseBatchResponse(response, chunk, backend)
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
            if (current.isNotEmpty() && length + added > budget) {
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

    private data class UidRule(val uid: Int, val rule: Int, val chain: Int)

    private sealed interface Prepared {
        data class Applicable(val key: String, val rules: List<UidRule>) : Prepared
        data class Skipped(val outcome: RuleOutcome) : Prepared
    }
}
