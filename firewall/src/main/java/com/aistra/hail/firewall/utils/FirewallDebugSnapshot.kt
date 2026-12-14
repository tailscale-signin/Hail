package com.aistra.hail.firewall.utils

import android.content.Context
import android.os.Build
import android.os.SystemClock
import android.provider.Settings
import android.util.Log
import com.aistra.hail.firewall.WorkingMode
import com.aistra.hail.firewall.firewall.ForegroundTaskWatcher
import com.aistra.hail.firewall.firewall.PerUidFirewall
import com.aistra.hail.firewall.firewall.FirewallDiagnosticVerification
import com.aistra.hail.firewall.ui.MainActivity
import com.aistra.hail.firewall.shizuku.ShizukuUserServiceManager
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import org.json.JSONObject

/** Aggregate saved evidence, optionally accompanied by an explicit bounded read-only observation. */
object FirewallDebugSnapshot {
    private const val KEY_AUTOMATIC_REPORT = "firewall_automatic_diagnostic_v1"

    fun recordAutomatic(context: Context, result: FreezeFirewallReconcileResult, deferredUnsupported: Int = 0) {
        // Diagnostics are best effort and cannot change a completed firewall outcome.
        runCatching {
            val report = JSONObject().apply {
                put("checked", result.checked)
                put("verified", result.verified)
                put("pending", result.pending)
                put("released", result.released)
                put("failures", result.errors.size)
                put("deferredUnsupported", deferredUnsupported.coerceAtLeast(0))
                put("categories", JSONArray(result.categories.toList().sorted()))
                put("elapsedRealtimeMs", SystemClock.elapsedRealtime())
                put("boot", Settings.Global.getInt(context.contentResolver, Settings.Global.BOOT_COUNT, -1))
            }
            context.getSharedPreferences(MainActivity.PREF_NAME, Context.MODE_PRIVATE)
                .edit().putString(KEY_AUTOMATIC_REPORT, report.toString()).apply()
        }.onFailure { Log.w("FirewallDebugSnapshot", "Could not retain automatic verification summary", it) }
    }

    suspend fun capture(context: Context, verifyCurrent: Boolean = false,
        includeTargetIdentifiers: Boolean = false): JSONObject {
        val saved = captureSaved(context, includeTargetIdentifiers)
        if (verifyCurrent && saved.optBoolean("available", false)) {
            val current = FirewallDiagnosticVerification.capture(context, includeTargetIdentifiers)
            saved.put("currentNetworkVerification", current)
            val observed = current.optString("status") == "COMPLETED"
            saved.put("freshNetworkVerification", observed)
            if (observed) saved.put("snapshotKind", "SAVED_STATE_WITH_EXPLICIT_READBACK")
        }
        return saved
    }

    private suspend fun captureSaved(context: Context, includeTargetIdentifiers: Boolean): JSONObject {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R)
            return JSONObject().put("available", false).put("reason", "UNSUPPORTED_ANDROID")
        return try {
            // A busy firewall operation must not indefinitely delay sharing a diagnostic.
            withTimeoutOrNull(1_500L) {
                withContext(Dispatchers.IO) {
                    FirewallUtils.stateLock.withLock {
                        val prefs = context.getSharedPreferences(MainActivity.PREF_NAME, Context.MODE_PRIVATE)
                        val now = SystemClock.elapsedRealtime()
                        val boot = Settings.Global.getInt(context.contentResolver, Settings.Global.BOOT_COUNT, -1)
                        val manualCurrentBoot = boot >= 0 && prefs.getInt(ManualFirewallState.KEY_BOOT, -2) == boot
                        val requested = ManualFirewallState.requestedKeys(prefs)
                        val pendingTargets = ManualFirewallState.pendingBlocks(prefs) + ManualFirewallState.pendingAllows(prefs)
                        val pendingEvidence = ManualFirewallState.pendingDiagnostics(prefs)
                        val journal = PerUidFirewall.savedJournalStatus(context)
                        val protection = ProtectionSnapshots.captureLocked(context)
                        JSONObject().apply {
                            put("schema", 2)
                            put("available", true)
                            put("snapshotKind", "SAVED_STATE")
                            put("freshNetworkVerification", false)
                            put("savedCountsAreLiveVerification", false)
                            put("backend", WorkingMode.of(context).name)
                            put("protectionSnapshot", JSONObject().apply {
                                put("revision", protection.revision)
                                put("evidenceScope", "SAVED_STATE_WITH_CURRENT_BOOT_READBACK_MARKERS")
                                put("livePacketTest", false)
                                put("manualRequested", protection.manualRequested)
                                put("verifiedBlockTargets", protection.activeVerifiedKeys.size)
                                put("outstandingProtectionPending", protection.pendingKeys.size)
                                put("outstandingProtectionUnsupported", protection.unsupportedKeys.size)
                                put("typedExclusions", JSONArray(protection.targets.values.mapNotNull { it.exclusion?.name }.distinct().sorted()))
                                put("scopeNames", JSONArray(protection.targets.values.map { it.networkScope.name }.distinct().sorted()))
                            })
                            put("capturedElapsedRealtimeMs", now)
                            put("manual", JSONObject().apply {
                                put("mode", FirewallUtils.firewallMode(prefs).name)
                                put("intent", ManualFirewallState.intent(prefs))
                                put("enabled", FirewallUtils.loadFirewallEnabled(prefs))
                                put("protection", ManualFirewallState.protection(prefs).name)
                                put("verifiedCurrentBoot", manualCurrentBoot)
                                put("requested", requested.size)
                                put("verified", if (manualCurrentBoot)
                                    ManualFirewallState.verifiedKeys(prefs).intersect(requested).size else 0)
                                put("activeVerified", if (manualCurrentBoot)
                                    ManualFirewallState.verifiedKeys(prefs).intersect(requested)
                                        .intersect(FirewallUtils.loadActivePackages(prefs)).size else 0)
                                put("pendingBlocks", ManualFirewallState.pendingBlocks(prefs).size)
                                put("pendingAllows", ManualFirewallState.pendingAllows(prefs).size)
                                put("pendingScopes", ManualFirewallState.pendingScopes(prefs).size)
                                put("pendingChain", ManualFirewallState.pendingChain(prefs))
                                put("pendingRetryable", pendingEvidence.retryableTargets)
                                put("pendingWithoutAutomaticRetry", (pendingTargets.size - pendingEvidence.retryableTargets).coerceAtLeast(0))
                                put("pendingUnclassified", pendingEvidence.unclassifiedTargets)
                                put("pendingCapabilityUpgrade", pendingEvidence.capabilityUpgradeTargets)
                                put("pendingUnsupportedUid", pendingEvidence.unsupportedTargets)
                                put("pendingLastFailureCategories", JSONArray(FirewallFailureCategories.sanitize(pendingEvidence.pendingCategories).toList()))
                                put("outstandingFailureRecords", pendingEvidence.outstandingFailures)
                                put("outstandingFailureCategories", JSONArray(FirewallFailureCategories.sanitize(pendingEvidence.outstandingCategories).toList()))
                            })
                            put("controlEvents", FirewallControlTrace.snapshot(prefs, includeTargetIdentifiers))
                            put("automatic", JSONObject().apply {
                                put("tracked", FreezeFirewall.tracked(context).size)
                                put("owners", FreezeFirewall.owners(prefs).size)
                                put("verified", FreezeFirewall.verifiedKeys(context, prefs).intersect(FreezeFirewall.owners(prefs)).size)
                                val pending = FreezeFirewall.retryKeys(context)
                                put("pending", pending.size)
                                put("deferredUnsupported", FreezeFirewall.deferredUnsupported(context, pending).size)
                            })
                            put("journal", JSONObject().apply {
                                put("readable", journal.readable)
                                put("savedBoot", journal.savedBoot ?: JSONObject.NULL)
                                put("currentBoot", boot >= 0 && journal.savedBoot == boot)
                                put("records", journal.recordCount.takeIf { it >= 0 } ?: JSONObject.NULL)
                                put("uniqueUids", journal.uniqueUidCount ?: JSONObject.NULL)
                                put("leasedRecords", journal.leasedCount ?: JSONObject.NULL)
                                put("pending", journal.pendingCount.takeIf { it >= 0 } ?: JSONObject.NULL)
                                put("manual", journal.manualCount.takeIf { it >= 0 } ?: JSONObject.NULL)
                                put("automatic", journal.automaticCount.takeIf { it >= 0 } ?: JSONObject.NULL)
                            })
                            if (WorkingMode.of(context) == WorkingMode.SHIZUKU) {
                                put("helper", ShizukuUserServiceManager.diagnosticSnapshot(context, now))
                            }
                            put("watcher", ForegroundTaskWatcher.diagnosticSnapshot(now))
                            // This report is produced by the receipt's fixed-vocabulary sanitizer.
                            // It contains capabilities and failure stages, never package/UID lists.
                            prefs.getString(ManualFirewallState.KEY_LAST_REPORT, null)
                                ?.takeIf { it.startsWith("Hail firewall diagnostic v2\n") && it.length <= 16_384 }
                                ?.let { report ->
                                    put("lastManualDiagnostic", report)
                                    val history = ManualFirewallState.diagnosticHistory(prefs, boot, now)
                                    put("lastManualOperation", JSONObject().apply {
                                        put("historical", true)
                                        put("currentBoot", history.currentBoot)
                                        put("ageMs", history.ageMs ?: JSONObject.NULL)
                                        put("errorScope", "HISTORICAL_OPERATION_ONLY")
                                        val operation = report.lineSequence().firstOrNull { it.startsWith("Operation: ") }
                                            ?.removePrefix("Operation: ")
                                        put("operation", operation?.takeIf { value -> FirewallOperationKind.entries.any { it.name == value } }
                                            ?: "UNKNOWN")
                                    })
                                }
                            prefs.getString(KEY_AUTOMATIC_REPORT, null)?.takeIf { it.length <= 4096 }?.let { saved ->
                                runCatching { JSONObject(saved) }.getOrNull()?.let { report ->
                                    put("lastAutomaticVerification", JSONObject().apply {
                                        put("historical", true)
                                        val currentBoot = boot >= 0 && report.optInt("boot", -2) == boot
                                        put("currentBoot", currentBoot)
                                        val at = report.optLong("elapsedRealtimeMs", -1)
                                        put("ageMs", if (currentBoot && at in 0L..now) now - at else JSONObject.NULL)
                                        listOf("checked", "verified", "pending", "released", "failures", "deferredUnsupported").forEach { key ->
                                            put(key, report.optInt(key, -1).takeIf { it >= 0 } ?: JSONObject.NULL)
                                        }
                                        val categories = report.optJSONArray("categories")
                                        put("categories", JSONArray(buildList {
                                            for (i in 0 until minOf(categories?.length() ?: 0, 32)) {
                                                val value = categories?.optString(i).orEmpty()
                                                if (value.matches(Regex("[A-Z_]{1,64}"))) add(value)
                                            }
                                        }))
                                    })
                                }
                            }
                        }
                    }
                }
            } ?: JSONObject().put("available", false).put("reason", "STATE_BUSY")
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            JSONObject().put("available", false).put("reason", "STATE_UNREADABLE")
        }
    }
}
