package com.aistra.hail.firewall.utils

import android.content.Context
import android.content.SharedPreferences
import android.os.SystemClock
import android.provider.Settings
import android.util.Log
import com.aistra.hail.firewall.ui.MainActivity
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.atomic.AtomicLong

/** Fixed-vocabulary control evidence. No package names, UIDs, or raw exception messages. */
object FirewallControlTrace {
    private const val KEY = "firewall_control_trace_v1"
    private const val LIMIT = 16
    private val sequence = AtomicLong()
    enum class Source { QUICK_SETTINGS, NOTIFICATION, FLOATING_BUTTON, WIDGET }
    enum class Action { TOGGLE, ENABLE, DISABLE }
    enum class Phase { QUEUED, STARTED, COMPLETED, FAILED }
    enum class Result { SUCCESS, PARTIAL, FAILED, CANCELLED }

    data class Event(val requestId: Long, val source: Source, val action: Action, val phase: Phase,
        val boot: Int, val atElapsedMs: Long, val durationMs: Long, val requestedEnabled: Boolean?,
        val manualIntent: Boolean? = null, val result: Result? = null,
        val protection: FirewallProtectionState? = null, val verified: Int = 0, val pending: Int = 0,
        val automaticProtection: Boolean? = null, val categories: Set<String> = emptySet(),
        val outstandingFailures: Int = 0, val outstandingCategories: Set<String> = emptySet())

    @Volatile var listener: ((Event) -> Unit)? = null

    class Request internal constructor(private val context: Context, private val initial: Event) {
        fun started() = emit(Phase.STARTED)
        fun completed(receipt: FirewallOperationReceipt) {
            val result = when {
                receipt.success && receipt.errors.isEmpty() && receipt.pendingCount == 0 && !receipt.pendingChain &&
                    receipt.pendingDiagnostics.outstandingFailures == 0 -> Result.SUCCESS
                receipt.success || receipt.verifiedCount > 0 -> Result.PARTIAL
                else -> Result.FAILED
            }
            emit(Phase.COMPLETED, receipt, result)
        }
        fun failed(cancelled: Boolean) = emit(Phase.FAILED, result = if (cancelled) Result.CANCELLED else Result.FAILED)
        private fun emit(phase: Phase, receipt: FirewallOperationReceipt? = null, result: Result? = null) {
            val now = SystemClock.elapsedRealtime()
            record(context, initial.copy(phase = phase, atElapsedMs = now,
                durationMs = (now - initial.atElapsedMs).coerceAtLeast(0),
                requestedEnabled = initial.requestedEnabled,
                manualIntent = receipt?.manualIntent, result = result, protection = receipt?.protection,
                verified = receipt?.verifiedCount ?: 0, pending = receipt?.pendingCount ?: 0,
                automaticProtection = receipt?.automaticProtection,
                categories = receipt?.let { FirewallFailureCategories.of(it.errors.values) }.orEmpty(),
                outstandingFailures = receipt?.pendingDiagnostics?.outstandingFailures ?: 0,
                outstandingCategories = receipt?.pendingDiagnostics?.outstandingCategories.orEmpty()))
        }
    }

    fun begin(context: Context, source: Source, enabled: Boolean?, requestedEnabled: Boolean? = enabled,
        requestId: Long? = null): Request {
        val app = context.applicationContext
        val event = Event(requestId ?: sequence.updateAndGet { previous -> maxOf(previous + 1, SystemClock.elapsedRealtimeNanos()) },
            source, when (enabled) { true -> Action.ENABLE; false -> Action.DISABLE; null -> Action.TOGGLE },
            Phase.QUEUED, runCatching { Settings.Global.getInt(app.contentResolver, Settings.Global.BOOT_COUNT, -1) }.getOrDefault(-1),
            SystemClock.elapsedRealtime(), 0, requestedEnabled)
        record(app, event)
        return Request(app, event)
    }

    @Synchronized private fun record(context: Context, event: Event) {
        runCatching {
            val prefs = context.getSharedPreferences(MainActivity.PREF_NAME, Context.MODE_PRIVATE)
            val old = snapshot(prefs)
            val saved = JSONArray()
            for (index in maxOf(0, old.length() - LIMIT + 1) until old.length()) saved.put(old.getJSONObject(index))
            saved.put(json(event))
            prefs.edit().putString(KEY, saved.toString()).apply()
        }.onFailure { Log.w("FirewallControl", "Could not retain control trace") }
        runCatching { listener?.invoke(event) }.onFailure { Log.w("FirewallControl", "Could not record control event") }
    }

    /** Read-only revalidation also bounds old or restored preference data before export. */
    fun snapshot(prefs: SharedPreferences): JSONArray {
        val raw = runCatching { prefs.getString(KEY, null) }.getOrNull()?.takeIf { it.length <= 32_768 } ?: return JSONArray()
        val saved = runCatching { JSONArray(raw) }.getOrNull() ?: return JSONArray()
        val result = JSONArray()
        for (index in maxOf(0, saved.length() - LIMIT) until saved.length()) {
            val item = saved.optJSONObject(index) ?: continue
            runCatching {
                val event = Event(item.getLong("requestId").also { require(it > 0) },
                    Source.valueOf(item.getString("source")), Action.valueOf(item.getString("action")),
                    Phase.valueOf(item.getString("phase")), item.getInt("boot").also { require(it >= -1) },
                    item.getLong("atElapsedMs").also { require(it >= 0) }, item.getLong("durationMs").also { require(it >= 0) },
                    if (item.isNull("requestedEnabled")) null else item.getBoolean("requestedEnabled"),
                    if (item.isNull("manualIntent")) null else item.getBoolean("manualIntent"),
                    if (item.isNull("result")) null else Result.valueOf(item.getString("result")),
                    if (item.isNull("protection")) null else FirewallProtectionState.valueOf(item.getString("protection")),
                    item.getInt("verified").also { require(it >= 0) }, item.getInt("pending").also { require(it >= 0) },
                    if (item.isNull("automaticProtection")) null else item.getBoolean("automaticProtection"),
                    item.optJSONArray("categories")?.let { codes -> (0 until minOf(codes.length(), 32))
                        .map { codes.optString(it) }.filter(::knownCategory).toSet() }.orEmpty(),
                    item.optInt("outstandingFailures", 0).also { require(it >= 0) },
                    item.optJSONArray("outstandingCategories")?.let { codes -> (0 until minOf(codes.length(), 32))
                        .map { codes.optString(it) }.filter(::knownCategory).toSet() }.orEmpty())
                result.put(json(event))
            }
        }
        return result
    }

    private fun knownCategory(code: String): Boolean = code in FirewallFailureCategories.sanitize(setOf(code))

    private fun json(event: Event) = JSONObject().apply {
        put("requestId", event.requestId); put("source", event.source.name); put("action", event.action.name)
        put("phase", event.phase.name); put("boot", event.boot); put("atElapsedMs", event.atElapsedMs)
        put("durationMs", event.durationMs); put("requestedEnabled", event.requestedEnabled ?: JSONObject.NULL)
        put("manualIntent", event.manualIntent ?: JSONObject.NULL); put("result", event.result?.name ?: JSONObject.NULL)
        put("protection", event.protection?.name ?: JSONObject.NULL); put("verified", event.verified.coerceAtLeast(0))
        put("pending", event.pending.coerceAtLeast(0)); put("automaticProtection", event.automaticProtection ?: JSONObject.NULL)
        put("categories", JSONArray(event.categories.filter(::knownCategory).sorted()))
        put("outstandingFailures", event.outstandingFailures.coerceAtLeast(0))
        put("outstandingCategories", JSONArray(event.outstandingCategories.filter(::knownCategory).sorted()))
    }
}
