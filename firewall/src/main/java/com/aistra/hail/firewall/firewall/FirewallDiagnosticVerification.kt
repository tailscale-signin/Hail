package com.aistra.hail.firewall.firewall

import android.content.Context
import android.os.Build
import android.os.SystemClock
import android.provider.Settings
import com.aistra.hail.firewall.WorkingMode
import com.aistra.hail.firewall.shizuku.ShizukuUserServiceManager
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import org.json.JSONObject
import org.json.JSONArray

/** Explicit-export readback. Never binds, migrates the journal, holds mutation locks, or writes a rule. */
internal object FirewallDiagnosticVerification {
    private const val TIMEOUT_MS = 1_200L
    private const val TARGET_LIMIT = 512
    private val probe = BoundedDiagnosticProbe<JSONObject>(CoroutineScope(SupervisorJob() + Dispatchers.IO), TIMEOUT_MS)

    internal fun targets(records: Map<Pair<Int, Int>, FirewallOwnership.Record>): List<Pair<Int, Int>> =
        records.filterValues { it.last == 2 && it.pending == null && !it.leased && it.keys.isNotEmpty() }
            .keys.sortedWith(compareBy<Pair<Int, Int>> { it.first }.thenBy { it.second })

    internal fun skipReason(record: FirewallOwnership.Record): String? = when {
        record.pending != null -> "PENDING_MUTATION"
        record.leased -> "TEMPORARY_LEASE"
        record.keys.isEmpty() -> "NO_PACKAGE_OWNERS"
        record.last != 2 -> "NOT_A_SETTLED_DENY"
        else -> null
    }

    internal fun counts(records: Map<Pair<Int, Int>, FirewallOwnership.Record>): Map<String, Int> = buildMap {
        put("journalRecords", records.size)
        put("uniqueUids", records.keys.map { it.first }.distinct().size)
        put("packageOwnerKeys", records.values.flatMap { it.keys }.toSet().size)
        put("settledDenyRules", records.values.count { skipReason(it) == null })
        records.values.mapNotNull(::skipReason).groupingBy { it }.eachCount().forEach { (reason, count) -> put(reason, count) }
    }

    suspend fun capture(context: Context, includeTargetIdentifiers: Boolean = false): JSONObject {
        if (Build.VERSION.SDK_INT < 33) return status("UNSUPPORTED_ANDROID")
        if (WorkingMode.of(context) != WorkingMode.SHIZUKU) return status("CACHED_SHIZUKU_REQUIRED")
        return try {
            when (val result = probe.sample { read(context.applicationContext, includeTargetIdentifiers) }) {
                is DiagnosticSample.Value -> result.value
                DiagnosticSample.Busy -> status("BUSY")
                DiagnosticSample.TimedOut -> status("TIMED_OUT")
            }
        } catch (cancelled: CancellationException) { throw cancelled
        } catch (_: Exception) { status("READBACK_UNAVAILABLE") }
    }

    private fun status(value: String) = JSONObject().apply {
        put("status", value)
        put("source", "EXPLICIT_EXPORT_READBACK")
        put("scope", "SAVED_SETTLED_DENY_UID_RULES")
        put("readOnly", true)
        put("timeoutMs", TIMEOUT_MS)
        put("appIdentityVerified", false)
        put("packetConnectivityTest", false)
    }

    private fun read(context: Context, includeTargetIdentifiers: Boolean): JSONObject {
        val started = SystemClock.elapsedRealtime()
        fun inBudget(): Boolean = SystemClock.elapsedRealtime() - started < TIMEOUT_MS
        val helper = ShizukuUserServiceManager.peek() ?: return status("HELPER_NOT_CACHED")
        val epoch = ShizukuUserServiceManager.bindingEpoch(helper) ?: return status("HELPER_NOT_CURRENT")
        if (!ShizukuUserServiceManager.supportsUidBatches(helper)) return status("HELPER_CAPABILITY_UNAVAILABLE")
        val before = FirewallJournal.peek(context) ?: return status("NO_SAVED_RULES")
        val boot = Settings.Global.getInt(context.contentResolver, Settings.Global.BOOT_COUNT, -1)
        if (boot < 0 || before.boot != boot) return status("SAVED_RULES_FROM_ANOTHER_BOOT")
        val targets = targets(before.records)
        if (targets.isEmpty()) return status("NO_SETTLED_DENY_RULES")
        if (targets.size > TARGET_LIMIT) return status("TARGET_LIMIT_EXCEEDED").put("requestedUidRules", targets.size)
        val chainBefore = FirewallBackendReply.chainState(helper.firewallChainState)
        val observed = mutableListOf<Result<Int>>()
        for (chunk in targets.chunked(128)) {
            if (!inBudget()) return status("TIMED_OUT")
            if (!FirewallObservationFence.sameEpoch(epoch, ShizukuUserServiceManager.bindingEpoch(helper)))
                return status("HELPER_CHANGED")
            val replies = helper.getUidFirewallRules(chunk.map { it.second }.toIntArray(), chunk.map { it.first }.toIntArray())
            observed.addAll(FirewallRuleBatchReply.decode(replies.joinToString(";"), chunk))
        }
        val chainAfter = FirewallBackendReply.chainState(helper.firewallChainState)
        val after = FirewallJournal.peek(context)
        if (!inBudget()) return status("TIMED_OUT")
        if (WorkingMode.of(context) != WorkingMode.SHIZUKU ||
            !FirewallObservationFence.sameEpoch(epoch, ShizukuUserServiceManager.bindingEpoch(helper))) return status("HELPER_CHANGED")
        if (after == null || after.boot != before.boot || after.revision != before.revision || after.records != before.records)
            return status("POLICY_CHANGED_DURING_READBACK")
        val needsChain = targets.any { it.second == 9 }
        val chainVerified = !needsChain || (chainBefore && chainAfter)
        val verified = targets.indices.count { index ->
            observed[index].getOrNull() == 2 && (targets[index].second != 9 || chainVerified)
        }
        return status("COMPLETED").apply {
            put("currentBoot", true)
            put("historical", false)
            put("capturedElapsedRealtimeMs", SystemClock.elapsedRealtime())
            put("durationMs", SystemClock.elapsedRealtime() - started)
            put("checkedUidRules", targets.size)
            put("verifiedUidRules", verified)
            put("unverifiedUidRules", targets.size - verified)
            put("unavailableUidRules", observed.count { it.isFailure })
            put("chainVerified", chainVerified)
            put("skippedJournalRecords", before.records.size - targets.size)
            put("countUnits", "PACKAGE_OWNER_KEYS_UIDS_AND_CHAIN_RULES_ARE_DISTINCT")
            put("journalCounts", JSONObject(counts(before.records)))
            put("targetIdentifiersIncluded", includeTargetIdentifiers)
            if (includeTargetIdentifiers) {
                put("journalRuleDetails", JSONArray(before.records.entries.take(TARGET_LIMIT).map { (target, record) ->
                    JSONObject().apply {
                        put("uid", target.first)
                        put("chain", target.second)
                        put("savedOwnerKeys", JSONArray(record.keys.sorted().take(64)))
                        put("ownerKeysOmitted", (record.keys.size - 64).coerceAtLeast(0))
                        put("skipReason", skipReason(record) ?: JSONObject.NULL)
                    }
                }))
                put("journalRuleDetailsOmitted", (before.records.size - TARGET_LIMIT).coerceAtLeast(0))
            }
        }
    }
}
