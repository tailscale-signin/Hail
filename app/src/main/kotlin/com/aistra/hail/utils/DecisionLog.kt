package com.aistra.hail.utils

import android.net.Uri
import android.os.Build
import android.os.SystemClock
import androidx.preference.PreferenceManager
import com.aistra.hail.BuildConfig
import com.aistra.hail.HailApp.Companion.app
import com.aistra.hail.app.HailData
import com.aistra.hail.firewall.utils.FirewallDebugSnapshot
import com.aistra.hail.shortcut.ShortcutBatchController
import com.aistra.hail.shortcut.ShortcutPinAccessibilityService
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.lang.reflect.InvocationTargetException
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.util.UUID
import java.util.concurrent.Executors

class DecisionTrace internal constructor(internal val session: String, source: String, action: String, mode: String) {
    internal val source = source.take(80)
    internal val action = action.take(80)
    internal val mode = mode.take(80)
    internal val id = UUID.randomUUID().toString()
    internal val started = SystemClock.elapsedRealtime()

    fun event(step: String, pkg: String? = null, vararg fields: Pair<String, Any?>) =
        DecisionLog.record(this, step, pkg, fields)

    fun error(step: String, pkg: String?, error: Throwable) {
        val cause = (error as? InvocationTargetException)?.targetException ?: error
        event(step, pkg, "errorType" to cause.javaClass.name, "error" to cause.message?.take(600))
    }

    fun skipped(pkg: String?, reason: String) = event("skipped", pkg, "reason" to reason)
}

/** Only Hail's own package decisions enter this log. A single queue orders writes, rotation and snapshots. */
object DecisionLog {
    const val PREF = "debug_decision_logging"
    private const val SEGMENT_BYTES = 2 * 1024 * 1024L
    private val preferences by lazy { PreferenceManager.getDefaultSharedPreferences(app) }
    @Volatile var enabled = preferences.getBoolean(PREF, false)
        private set
    private var session: String? = null
    private var sequence = 0L
    private val worker by lazy { Executors.newSingleThreadExecutor { task -> Thread(task, "Hail decision log") } }
    private val dispatcher by lazy { worker.asCoroutineDispatcher() }
    private val files by lazy { DecisionLogFiles(File(app.noBackupFilesDir, "decision-log"), SEGMENT_BYTES) }
    private val queue = DecisionLogQueue(eventLimit = 2048, payloadLimitBytes = 4 * 1024 * 1024)
    private var writeFailures = 0L // Writer thread only
    private var eventsWritten = 0L
    private var maxQueueDelayMs = 0L
    private var flushes = 0L
    private var maxFlushMs = 0L
    private val utc by lazy {
        SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss.SSS'Z'", Locale.US).apply { timeZone = TimeZone.getTimeZone("UTC") }
    }

    @Synchronized fun setEnabled(value: Boolean) {
        if (value == enabled) return
        if (value) {
            enabled = true
            ensureSession()
        } else {
            val trace = DecisionTrace(ensureSession(), "settings", "logging", HailData.workingMode)
            trace.event("logging_stopped")
            enabled = false
            session = null
            worker.execute {
                try {
                    flush()
                    files.close()
                } catch (e: Exception) { writeFailure(e) }
            }
        }
        preferences.edit().putBoolean(PREF, value).apply()
    }

    // Called only under this object's monitor, including the first request after process restart.
    private fun ensureSession(): String {
        session?.let { return it }
        val id = UUID.randomUUID().toString()
        session = id
        sequence = 0
        DecisionTrace(id, "hail", "logging", HailData.workingMode).event("session_started", null,
            "version" to BuildConfig.VERSION_NAME, "build" to BuildConfig.VERSION_CODE,
            "manufacturer" to Build.MANUFACTURER, "model" to Build.MODEL, "android" to Build.VERSION.RELEASE,
            "sdk" to Build.VERSION.SDK_INT, "appUid" to android.os.Process.myUid())
        return id
    }

    fun change(source: String, frozen: Boolean, mode: String = HailData.workingMode, pkg: String? = null) =
        begin(source, if (frozen) "freeze" else "unfreeze", mode, pkg)

    fun begin(source: String, action: String, mode: String = HailData.workingMode, pkg: String? = null): DecisionTrace? {
        if (!enabled) return null
        return synchronized(this) {
            if (!enabled) null else DecisionTrace(ensureSession(), source, action, mode).also { it.event("request", pkg) }
        }
    }

    @Synchronized internal fun record(trace: DecisionTrace, step: String, pkg: String?, fields: Array<out Pair<String, Any?>>) {
        if (!enabled || session != trace.session) return
        val seq = ++sequence
        val time = System.currentTimeMillis()
        val enqueuedAt = SystemClock.elapsedRealtime()
        val elapsed = enqueuedAt - trace.started
        // Copy bounded scalar payloads before queueing; never retain a caller's large object or string.
        val packageName = pkg?.take(256)
        val boundedStep = step.take(80)
        val values = fields.map { (key, value) ->
            key.take(80) to when (value) {
                null, is Boolean, is Byte, is Short, is Int, is Long, is Float, is Double -> value
                else -> value.toString().take(600)
            }
        }
        // This bounds retained string/field payload as well as the number of queued tasks.
        val payloadBytes = (512L + 2L * (packageName?.length ?: 0) +
            2L * (trace.source.length + trace.action.length + trace.mode.length + boundedStep.length) +
            values.sumOf { (key, value) -> 64L + 2L * key.length + if (value is String) 2L * value.length else 16L })
            .coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
        if (!queue.acquire(payloadBytes)) return
        worker.execute {
            maxQueueDelayMs = maxOf(maxQueueDelayMs, SystemClock.elapsedRealtime() - enqueuedAt)
            try {
                val row = JSONObject().apply {
                    put("time", utc.format(Date(time)))
                    put("session", trace.session)
                    put("seq", seq)
                    put("operation", trace.id)
                    put("elapsedMs", elapsed)
                    put("source", trace.source)
                    put("action", trace.action)
                    put("mode", trace.mode)
                    put("androidUser", HPackages.myUserId)
                    put("step", boundedStep)
                    packageName?.let { put("package", it) }
                    values.forEach { (key, value) -> put(key, value ?: JSONObject.NULL) }
                }
                val output = if (DiagnosticPrivacy.enabled(app)) DiagnosticPrivacy.recorder.redact(row) else row
                val bytes = (output.toString() + "\n").toByteArray(Charsets.UTF_8)
                files.append(bytes)
                eventsWritten++
            } catch (e: Exception) {
                writeFailure(e)
            } finally {
                if (queue.release(payloadBytes)) {
                    try { flush() } catch (e: Exception) { writeFailure(e) }
                }
            }
        }
    }

    private fun writeFailure(error: Exception) {
        if (writeFailures++ == 0L) HLog.e(error)
    }

    private fun flush() {
        val started = SystemClock.elapsedRealtime()
        if (files.flush()) {
            flushes++
            maxFlushMs = maxOf(maxFlushMs, SystemClock.elapsedRealtime() - started)
        }
    }

    /** All earlier writes run before deletion. If recording is on, later events start a new history. */
    suspend fun clear() = withContext(dispatcher) {
        files.clear()
        writeFailures = 0L
    }

    suspend fun export(uri: Uri) {
        // Serialize with normal initialization and its AtomicFile recovery. A separate store reader
        // could otherwise race the first durable write after the controller is initialized.
        val batchInitializationError = runCatching { ShortcutBatchController.initialize(app) }.exceptionOrNull()
        // Keep firewall evidence in the ordinary export; users should not need a separate
        // clipboard diagnostic to distinguish frozen packages from verified network rules.
        val firewallSnapshot = FirewallDebugSnapshot.capture(app)
        // Snapshot the bounded files on the writer queue before handing data to the chosen document provider.
        val exportQueuedAt = SystemClock.elapsedRealtime()
        val snapshot = withContext(dispatcher) {
            val exportQueueWaitMs = SystemClock.elapsedRealtime() - exportQueuedAt
            flush()
            // Include durable progress even if recording was enabled only after a shortcut stall.
            // Do not export the entire package inventory or any accessibility screen contents.
            val batchSnapshot = ShortcutBatchController.state.value
            val header = JSONObject().apply {
                put("format", "Hail decision log")
                put("schema", 1)
                put("enabledSettings", JSONObject().apply {
                    put("0", "DEFAULT"); put("1", "ENABLED"); put("2", "DISABLED")
                    put("3", "DISABLED_USER"); put("4", "DISABLED_UNTIL_USED")
                })
                put("exportedUtc", utc.format(Date()))
                put("version", BuildConfig.VERSION_NAME)
                put("build", BuildConfig.VERSION_CODE)
                put("buildCommit", BuildConfig.GIT_COMMIT_SHA)
                put("manufacturer", Build.MANUFACTURER)
                put("model", Build.MODEL)
                put("sdk", Build.VERSION.SDK_INT)
                put("androidUser", HPackages.myUserId)
                put("workingModeAtExport", HailData.workingMode)
                put("recordingAtExport", enabled)
                put("firewall", firewallSnapshot)
                put("retentionBytes", 2 * SEGMENT_BYTES)
                put("writeErrorsThisProcess", writeFailures)
                put("writerThisProcess", JSONObject().apply {
                    val stats = queue.stats()
                    put("eventsWritten", eventsWritten)
                    put("droppedEvents", stats.droppedEvents)
                    put("pendingEvents", stats.pendingEvents)
                    put("peakPendingEvents", stats.peakPendingEvents)
                    put("eventLimit", queue.eventLimit)
                    put("pendingPayloadBytes", stats.pendingPayloadBytes)
                    put("peakPendingPayloadBytes", stats.peakPendingPayloadBytes)
                    put("payloadLimitBytes", queue.payloadLimitBytes)
                    put("maxQueueDelayMs", maxQueueDelayMs)
                    put("exportQueueWaitMs", exportQueueWaitMs)
                    put("flushes", flushes)
                    put("maxFlushMs", maxFlushMs)
                })
                batchSnapshot.takeIf { it.initialized && it.batchId != null }?.let { batch ->
                    put("shortcutBatch", JSONObject().apply {
                        put("batch", batch.batchId)
                        put("status", batch.status.name)
                        put("completed", batch.completed)
                        put("total", batch.total)
                        put("added", batch.added.size)
                        put("existing", batch.existing.size)
                        put("skipped", batch.skipped.size)
                        put("automatic", batch.automatic)
                        put("launcher", batch.launcherPackage)
                        put("reason", batch.message ?: JSONObject.NULL)
                        batch.awaiting?.let { pending ->
                            put("pendingPackage", pending.packageName)
                            put("request", pending.requestId)
                            put("approved", pending.approvalReceived)
                            put("observed", pending.confirmationObserved)
                            put("clicked", pending.automationClicked)
                            put("dismissed", pending.confirmationDismissed)
                        }
                        put("assistantConnected", ShortcutPinAccessibilityService.isConnected())
                        put("assistantDiagnostic", ShortcutPinAccessibilityService.diagnosticState().take(768))
                    })
                }
                batchInitializationError?.let { put("shortcutSnapshotError", it.javaClass.simpleName) }
            }
            listOf((header.toString() + "\n").toByteArray(Charsets.UTF_8)) +
                files.snapshot()
        }
        withContext(Dispatchers.IO) {
            val output = app.contentResolver.openOutputStream(uri, "wt") ?: throw IOException("Cannot open export document")
            val redactor = if (DiagnosticPrivacy.enabled(app))
                com.aistra.hail.firewall.privacy.DiagnosticRedactor(UUID.randomUUID().toString()) else null
            output.use { stream -> snapshot.forEach { segment ->
                if (redactor == null) stream.write(segment)
                else segment.toString(Charsets.UTF_8).lineSequence().filter { it.isNotBlank() }.forEach { line ->
                    stream.write((redactor.redactLine(line) + "\n").toByteArray(Charsets.UTF_8))
                }
            } }
        }
    }

    fun suggestedName(): String = if (DiagnosticPrivacy.enabled(app)) "Hail-debug-redacted.jsonl" else "Hail-debug-" +
        SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(Date()) + ".jsonl"
}
