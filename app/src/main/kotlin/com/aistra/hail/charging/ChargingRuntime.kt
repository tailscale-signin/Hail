package com.aistra.hail.charging

import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import android.os.SystemClock
import com.aistra.hail.utils.DecisionLog
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlin.math.abs

internal data class BatteryReading(val percent: Int?, val wired: Boolean, val temperature: Float?,
    val currentMa: Int?, val status: Int) {
    val healthy get() = temperature != null && temperature in 0f..45f
    companion object {
        fun read(context: Context): BatteryReading {
            // A missing sticky broadcast is unknown telemetry. Let the policy release owned requests.
            val battery = try { context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED)) }
                catch (_: RuntimeException) { null }
            val level = battery?.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) ?: -1
            val scale = battery?.getIntExtra(BatteryManager.EXTRA_SCALE, -1) ?: -1
            val plugged = battery?.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) ?: 0
            val temp = battery?.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, Int.MIN_VALUE)
            val current = try {
                context.getSystemService(BatteryManager::class.java)?.getIntProperty(BatteryManager.BATTERY_PROPERTY_CURRENT_NOW)
            } catch (_: RuntimeException) { null }
            return BatteryReading(if (scale > 0 && level in 0..scale) (level.toLong() * 100 / scale).toInt() else null,
                plugged == BatteryManager.BATTERY_PLUGGED_AC || plugged == BatteryManager.BATTERY_PLUGGED_USB,
                temp?.takeIf { it != Int.MIN_VALUE }?.div(10f),
                current?.takeIf { it != Int.MIN_VALUE }?.div(1000),
                battery?.getIntExtra(BatteryManager.EXTRA_STATUS, BatteryManager.BATTERY_STATUS_UNKNOWN)
                    ?: BatteryManager.BATTERY_STATUS_UNKNOWN)
        }
    }
}
internal object ChargingRuntime {
    data class Snapshot(val message: String = "Not running", val battery: BatteryReading? = null,
        val endpoint: String? = null, val pending: Boolean = false)
    private val mutable = MutableStateFlow(Snapshot())
    val state = mutable.asStateFlow()
    private val lock = Mutex()
    private var sessionRecovered = false
    private var ownedInProcess = false
    private var uncertainWrite = false
    private var lastWrite = 0L
    private var first: ChargingObservation? = null
    private var second: ChargingObservation? = null
    private var firstModes: Map<String, String> = emptyMap()
    private var secondModes: Map<String, String> = emptyMap()
    private var firstEvidence = ""
    private var secondEvidence = ""
    private var qualificationIdentity: AsusChargingBackend.Identity? = null
    private var lastMessage = ""
    private val recentCurrent = ArrayDeque<Pair<Long, Int>>()

    private fun currentEvidence(battery: BatteryReading, owns: Boolean): String {
        if (!owns || !battery.wired || !battery.healthy) {
            recentCurrent.clear()
            return "no active Hail request"
        }
        val now = SystemClock.elapsedRealtime()
        while (recentCurrent.isNotEmpty() && now - recentCurrent.first().first > 180_000)
            recentCurrent.removeFirst()
        val current = battery.currentMa
        if (current == null) {
            recentCurrent.clear()
            return "battery current unavailable"
        }
        if (recentCurrent.isEmpty() || now - recentCurrent.last().first >= 10_000) {
            recentCurrent.addLast(now to current)
            if (recentCurrent.size > 6) recentCurrent.removeFirst()
        }
        val values = recentCurrent.map { it.second }
        return when {
            values.size < 3 -> "collecting current samples (${values.size}/3)"
            values.all { abs(it.toLong()) <= 50 } -> "sustained near-zero reported battery current"
            values.all { it < -50 } -> "sustained reported battery discharge; external power may be inadequate"
            values.all { it > 50 } -> "sustained reported battery charging; bypass not established"
            else -> "variable reported battery current; bypass not established"
        }
    }
    data class QualificationProgress(val step: Int = 0, val identity: AsusChargingBackend.Identity? = null,
        val evidence: String = "No qualification captures", val systemWide: Boolean = true)
    private val qualificationMutable = MutableStateFlow(QualificationProgress())
    val qualification = qualificationMutable.asStateFlow()
    data class ModeTest(val report: String = "Not tested", val passed: Boolean = false,
        val identity: AsusChargingBackend.Identity? = null, val endpoint: ChargingEndpoint? = null,
        val port: String? = null, val restoredAt: Long? = null) {
        fun canConfirm(now: Long, battery: BatteryReading): Boolean =
            passed && restoredAt != null && now >= restoredAt && now - restoredAt <= 300_000L &&
                battery.wired && battery.healthy && battery.percent != null && battery.percent in 25..85
        fun validFor(current: AsusChargingBackend.Identity?, target: ChargingEndpoint?, selectedPort: String) =
            passed && current != null && current == identity && target != null && target == endpoint && selectedPort == port
    }
    private val modeTestMutable = MutableStateFlow(ModeTest())
    val modeTest = modeTestMutable.asStateFlow()
    data class DelayedCapture(val running: Boolean = false, val message: String = "")
    private val delayedMutable = MutableStateFlow(DelayedCapture())
    val delayedCapture = delayedMutable.asStateFlow()
    private val captureScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var captureJob: Job? = null

    // UI-thread entry points. Only read-only probes and a qualification record are
    // involved; no foreground-service exemption or wake lock is requested.
    fun scheduleCapture(context: Context, step: Int, systemWide: Boolean) {
        if (captureJob?.isActive == true) return
        val expected = AsusChargingBackend.identity()
        if (expected == null) {
            delayedMutable.value = DelayedCapture(message = "Authorized Shizuku required")
            return
        }
        val app = context.applicationContext
        delayedMutable.value = DelayedCapture(true, "Capture in 20 seconds: switch to the selected native charging controls now")
        val deadline = SystemClock.elapsedRealtime() + 20_000
        captureJob = captureScope.launch {
            try {
                delay(20_000)
                check(SystemClock.elapsedRealtime() <= deadline + 10_000) { "Capture timing missed while app was suspended; retry" }
                delayedMutable.value = DelayedCapture(true, "Capturing native charging state")
                val result = capture(app, step, expected, systemWide)
                delayedMutable.value = DelayedCapture(message = result)
            } catch (cancelled: CancellationException) {
                delayedMutable.value = DelayedCapture(message = "Delayed capture cancelled")
                throw cancelled
            } catch (error: Exception) {
                delayedMutable.value = DelayedCapture(message = error.message ?: "Delayed capture failed")
            }
        }
    }
    fun cancelCapture() { captureJob?.cancel() }

    suspend fun resetQualification(context: Context) = withContext(Dispatchers.IO) {
        lock.withLock {
            val store = ChargingStore(context)
            store.beginQualification()
            modeTestMutable.value = ModeTest()
            store.saveQualificationReport("Qualification reset; new captures required")
            first = null; second = null; qualificationIdentity = null
            firstModes = emptyMap(); secondModes = emptyMap()
            firstEvidence = ""; secondEvidence = ""
            qualificationMutable.value = QualificationProgress()
        }
    }

    suspend fun discover(): String = withContext(Dispatchers.IO) {
        lock.withLock {
            val id = requireNotNull(AsusChargingBackend.identity()) {
                "Unsupported model/user or authorized shell/root Shizuku not ready"
            }
            AsusChargingBackend.discover(id)
        }
    }

    private fun publish(message: String, battery: BatteryReading?, store: ChargingStore) {
        if (!store.pending() || battery?.wired != true || !ownedInProcess) recentCurrent.clear()
        mutable.value = Snapshot(message, battery, store.grant()?.endpoint?.name, store.pending())
        if (message != lastMessage) {
            lastMessage = message
            DecisionLog.begin("charging", "controller")?.complete("observed",
                "state" to message, "level" to battery?.percent, "pending" to store.pending())
        }
    }

    suspend fun configure(context: Context, config: ChargingConfig) = withContext(Dispatchers.IO) {
        lock.withLock {
            val store = ChargingStore(context)
            if (config.enabled) {
                val id = requireNotNull(AsusChargingBackend.identity()) { "Authorized Shizuku required" }
                val grant = requireNotNull(store.grant()) { "Complete hardware qualification first" }
                check(store.matches(grant, id)) { "Firmware or privilege changed; qualify again" }
                check(grant.validated) { "Complete the supervised ASUS mode test and confirm physical bypass first" }
            }
            store.save(config)
        }
    }

    suspend fun capture(context: Context, step: Int, expected: AsusChargingBackend.Identity? = null,
        systemWide: Boolean = true): String = withContext(Dispatchers.IO) {
        lock.withLock {
            val store = ChargingStore(context)
            check(!store.config().enabled && !store.pending()) { "Stop automation and restore charging first" }
            val battery = BatteryReading.read(context)
            check(battery.wired && battery.healthy && battery.percent != null && battery.percent in 25..85) {
                "Use wired power, a healthy battery temperature and 25–85% charge"
            }
            val id = requireNotNull(AsusChargingBackend.identity()) { "Supported ASUS and authorized Shizuku required" }
            check(expected == null || expected == id) { "Shizuku session changed; restart qualification" }
            check(step == 0 || (qualificationIdentity == id && qualificationMutable.value.step == step &&
                    qualificationMutable.value.systemWide == systemWide)) {
                "Qualification stage changed; restart or use the current stage"
            }
            if (step == 0) {
                store.beginQualification()
                modeTestMutable.value = ModeTest()
                first = null; second = null; qualificationIdentity = null
                firstModes = emptyMap(); secondModes = emptyMap()
                firstEvidence = ""; secondEvidence = ""
                qualificationMutable.value = QualificationProgress()
                store.saveQualificationReport("New qualification started; previous authorization revoked")
            }
            val observation = AsusChargingBackend.observe(id)
            var scanNote = ""
            val modes = try { AsusChargingBackend.differential(id) }
            catch (cancelled: CancellationException) { throw cancelled }
            catch (error: Exception) {
                scanNote = "\nAdditional mode scan unavailable: " + (error.message ?: "unknown error")
                emptyMap()
            }
            check(AsusChargingBackend.identity() == id) { "Shizuku session changed during capture" }
            val captureNote = "\nRead-only mode attributes: ${modes.size}; battery: $battery; elapsedMs=${SystemClock.elapsedRealtime()}" + scanNote
            when (step) {
                0 -> {
                    first = observation; second = null; qualificationIdentity = id
                    firstModes = modes; secondModes = emptyMap()
                    firstEvidence = "Native source: " + (if (systemWide) "System Battery Charging Mode" else "Game Genie (diagnostic only)") +
                        "\nOFF: " + observation.summary() + captureNote
                    secondEvidence = ""
                    store.saveQualificationReport(firstEvidence)
                    qualificationMutable.value = QualificationProgress(1, id, firstEvidence, systemWide)
                    "Normal charging captured; enable native bypass in the same source, then capture ON"
                }
                1 -> {
                    check(first != null && qualificationIdentity == id) { "Capture normal charging again" }
                    if (systemWide && AsusGlobalModeProfile.supports(id.fingerprint) &&
                        !ChargingQualification.hasTransition(requireNotNull(first), observation, true)) {
                        val report = firstEvidence + "\nON ATTEMPT REJECTED: " + observation.summary() + captureNote +
                            "\nNo allowlisted mode changed. OFF retained. Retry ON using delayed capture while native bypass is selected."
                        store.saveQualificationReport(report)
                        qualificationMutable.value = QualificationProgress(1, id, report, systemWide)
                        return@withLock "Bypass transition not observed; OFF retained. Use delayed ON capture in ASUS settings."
                    }
                    second = observation; secondModes = modes
                    secondEvidence = "ON: " + observation.summary() + captureNote
                    store.saveQualificationReport(firstEvidence + "\n" + secondEvidence)
                    qualificationMutable.value = QualificationProgress(2, id, firstEvidence + "\n" + secondEvidence, systemWide)
                    "Native bypass captured; turn it OFF, then capture restored state"
                }
                2 -> {
                    check(qualificationIdentity == id) { "Connection changed; start again" }
                    val endpoints = ChargingQualification.candidates(requireNotNull(first), requireNotNull(second), observation,
                        allowAsusGlobal = systemWide && AsusGlobalModeProfile.supports(id.fingerprint))
                    val changes = ChargingDifferential.reversibleChanges(firstModes, secondModes, modes)
                    val evidence = firstEvidence + "\n" + secondEvidence + "\nRESTORED: " + observation.summary() + captureNote +
                        "\nReversible native mode changes (read-only, not write authorization):\n" +
                        changes.take(60).joinToString("\n").ifEmpty { "None observed; access or timing may be limiting" }
                    store.saveQualificationReport(evidence)
                    qualificationMutable.value = QualificationProgress(2, id, evidence, systemWide)
                    if (!systemWide) {
                        val report = evidence + "\nGame Genie evidence only; qualify through system charging mode before automation."
                        store.saveQualificationReport(report)
                        first = null; second = null; qualificationIdentity = null
                        firstModes = emptyMap(); secondModes = emptyMap()
                        firstEvidence = ""; secondEvidence = ""
                        qualificationMutable.value = QualificationProgress(evidence = report, systemWide = false)
                        return@withLock "Game Genie comparison saved; no global charging authorization granted"
                    }
                    val endpoint = endpoints.firstOrNull { it.experimental } ?: endpoints.firstOrNull()
                    if (endpoint == null) {
                        val retryOn = AsusGlobalModeProfile.supports(id.fingerprint) &&
                            !ChargingQualification.hasTransition(requireNotNull(first), requireNotNull(second), true)
                        val hint = if (retryOn) {
                            second = null; secondModes = emptyMap(); secondEvidence = ""
                            "OFF retained; retry ON using delayed capture in native settings."
                        } else "No reversible candidate yet. Retry restored OFF or restart if native labels were incorrect."
                        val report = evidence + "\n" + hint
                        store.saveQualificationReport(report)
                        qualificationMutable.value = QualificationProgress(if (retryOn) 1 else 2, id, report, systemWide)
                        return@withLock hint
                    }
                    store.qualify(ChargingGrant(endpoint, id.fingerprint, id.uid))
                    first = null; second = null; qualificationIdentity = null
                    firstModes = emptyMap(); secondModes = emptyMap()
                    firstEvidence = ""; secondEvidence = ""
                    val completed = evidence + "\nSelected: " + endpoint.name +
                        if (endpoint.experimental) "\nExperimental native selector only; supervised write/restore test and physical confirmation required." else ""
                    store.saveQualificationReport(completed)
                    qualificationMutable.value = QualificationProgress(evidence = completed)
                    if (endpoint.experimental) "ASUS mode selector staged: ${endpoint.name}. Run supervised test; automation remains locked."
                    else "Candidate qualified: ${endpoint.name}. Automated writes require readback; electrical bypass is not proven."
                }
                else -> error("Unknown capture step")
            }
        }
    }

    /** A user-initiated, bounded test, never started by policy or discovery. */
    suspend fun testGlobalMode(context: Context, port: String): String = withContext(Dispatchers.IO) {
        lock.withLock {
            require(port in setOf("Side USB-C", "Bottom USB-C"))
            val store = ChargingStore(context)
            val grant = requireNotNull(store.grant()) { "Capture all three native states first" }
            val id = requireNotNull(AsusChargingBackend.identity()) { "Authorized Shizuku required" }
            check(grant.endpoint.experimental && !grant.validated && store.matches(grant, id)) {
                "Staged firmware-matched ASUS selector required"
            }
            check(!store.config().enabled && !store.pending()) { "Stop automation and restore charging first" }
            val battery = BatteryReading.read(context)
            check(battery.wired && battery.healthy && battery.percent != null && battery.percent in 25..85) {
                "Keep wired power, healthy temperature and 25–85% charge"
            }
            check(AsusChargingBackend.observe(id).value(grant.endpoint) == 0) {
                "Restore the captured native normal charging mode before testing"
            }
            modeTestMutable.value = ModeTest("Testing native selector; restoration required before automation")
            val evidence = mutableListOf("User-declared port: $port; physical port detection unavailable")
            val baseline = mutableListOf<Int?>()
            val bypass = mutableListOf<Int?>()
            // Observe stable normal charging before acquiring durable write ownership.
            try {
                repeat(3) {
                    if (it > 0) delay(3_000)
                    val sample = BatteryReading.read(context)
                    evidence += "Normal baseline ${it + 1}: $sample"
                    check(sample.wired && sample.healthy && sample.percent != null && sample.percent in 25..85) {
                        "Power or battery condition changed before test"
                    }
                    check(AsusChargingBackend.observe(id).value(grant.endpoint) == 0) { "Native normal mode changed before test" }
                    baseline += sample.currentMa
                }
                check(ChargingCurrentQualification.baselineReady(baseline)) {
                    "Normal charging baseline inconclusive; retry with three stable positive current readings (at least 100 mA each)"
                }
            } catch (cancelled: CancellationException) {
                modeTestMutable.value = ModeTest("Baseline capture cancelled; no test write issued")
                throw cancelled
            } catch (error: Exception) {
                val report = (evidence + (error.message ?: "Baseline unavailable") + "No test write issued.").joinToString("\n")
                modeTestMutable.value = ModeTest(report)
                store.saveQualificationReport(store.qualificationReport().substringBefore("\nSupervised mode test:") +
                    "\nSupervised mode test:\n" + report)
                return@withLock report
            }
            var restored = false
            var accepted = false
            var failure: String? = null
            store.pending(true)
            // Start visible recovery monitor before issuing a mutation. Its tick waits for this lock.
            if (!ChargingMonitorService.start(context)) {
                store.pending(false)
                error("Android refused recovery monitor startup; no test write was issued")
            }
            try {
                AsusChargingBackend.set(grant.endpoint, 0, 1, id)
                evidence += "Mode selector write read back: raw=${grant.endpoint.raw(1)}"
                repeat(3) {
                    delay(5_000)
                    val sample = BatteryReading.read(context)
                    evidence += "Test sample ${it + 1}: $sample"
                    bypass += sample.currentMa
                    check(sample.wired && sample.healthy && sample.percent != null && sample.percent in 25..85) {
                        "Power or battery condition changed during test"
                    }
                    check(AsusChargingBackend.observe(id).value(grant.endpoint) == 1) { "Native mode changed during test" }
                }
                evidence += "Current assessment: " + ChargingCurrentQualification.assessment(baseline, bypass)
                accepted = ChargingCurrentQualification.supportsBypass(baseline, bypass)
                if (!accepted) failure = "Selector readback alone is insufficient; authorization remains locked. Retry with stable load and power."
            } catch (cancelled: CancellationException) {
                failure = "Test cancelled"
                throw cancelled
            } catch (error: Exception) {
                failure = error.message ?: "Test failed"
            } finally {
                withContext(NonCancellable) {
                    try {
                        when (AsusChargingBackend.observe(id).value(grant.endpoint)) {
                            1 -> AsusChargingBackend.set(grant.endpoint, 1, 0, id)
                            0 -> Unit
                            else -> error("Native selector unreadable or unexpected; restore manually")
                        }
                        store.pending(false)
                        restored = true
                        evidence += "Original native mode restored: raw=${grant.endpoint.raw(0)}"
                        evidence += "Restored battery: ${BatteryReading.read(context)}"
                    } catch (error: Exception) {
                        uncertainWrite = true
                        evidence += "Restoration pending: ${error.message ?: "unknown"}"
                    }
                    val passed = accepted && restored
                    val report = (evidence + listOfNotNull(failure) + listOf(
                        "Settings readback is not electrical bypass proof. Verify ASUS native labels and physical power path before authorizing automation."
                    )).joinToString("\n")
                    modeTestMutable.value = ModeTest(report, passed, id, grant.endpoint, port, SystemClock.elapsedRealtime())
                    store.saveQualificationReport(store.qualificationReport().substringBefore("\nSupervised mode test:") +
                        "\nSupervised mode test:\n" + report)
                    publish(if (!restored) "ASUS mode test restoration pending"
                        else if (passed) "ASUS mode test passed telemetry gate; original mode restored"
                        else "ASUS mode test inconclusive or failed; original mode restored",
                        BatteryReading.read(context), store)
                }
            }
            modeTestMutable.value.report
        }
    }

    /** Explicit user confirmation of native UI and physical measurements, not inferred from settings readback. */
    suspend fun confirmGlobalMode(context: Context, port: String) = withContext(Dispatchers.IO) {
        lock.withLock {
            val store = ChargingStore(context)
            val grant = requireNotNull(store.grant()) { "No staged ASUS selector" }
            val id = requireNotNull(AsusChargingBackend.identity()) { "Authorized Shizuku required" }
            check(grant.endpoint.experimental && !grant.validated && store.matches(grant, id) &&
                !store.pending() && !store.config().enabled &&
                modeTestMutable.value.validFor(id, grant.endpoint, port)) { "Repeat the supervised test for this port first" }
            check(AsusChargingBackend.observe(id).value(grant.endpoint) == 0) { "Restore the captured normal mode first" }
            val battery = BatteryReading.read(context)
            check(modeTestMutable.value.canConfirm(SystemClock.elapsedRealtime(), battery) &&
                AsusChargingBackend.identity() == id) {
                "Repeat the supervised test. Confirm within five minutes on the same wired port at 25–85% and healthy temperature."
            }
            store.qualify(grant.copy(validated = true))
            store.saveQualificationReport(store.qualificationReport() + "\nUser confirmed native labels and physical bypass evidence for $port; port detection unavailable, not independently certified.")
            modeTestMutable.value = ModeTest("User-confirmed experimental selector authorized; physical bypass is not independently certified")
        }
    }

    suspend fun tick(context: Context) = withContext(Dispatchers.IO) {
        lock.withLock {
            val store = ChargingStore(context)
            var battery = BatteryReading.read(context)
            var config = store.config()
            try {
                if (config.boost && (battery.percent == 100 || !battery.wired)) {
                    config = config.copy(boost = false)
                    store.save(config)
                }
                if (config.startWithinRange && (!config.enabled || config.boost ||
                        battery.percent?.let { it <= config.range.lower } == true || store.pending())) {
                    config = config.copy(startWithinRange = false)
                    store.save(config)
                }
                if (!config.enabled && !store.pending()) {
                    publish("Automation off; ASUS controls charging", battery, store)
                    return@withLock
                }
                val grant = store.grant()
                val identity = AsusChargingBackend.identity()
                if (grant == null || identity == null || !store.matches(grant, identity)) {
                    recentCurrent.clear()
                    if (store.pending()) uncertainWrite = true
                    publish(if (store.pending()) "Restoration pending — reconnect qualified Shizuku or turn off native bypass manually"
                        else if (grant == null) "No qualified backend; complete hardware qualification"
                        else if (identity == null) "Authorized ASUS Shizuku session unavailable"
                        else "Firmware or privilege changed; qualification required", battery, store)
                    return@withLock
                }
                // Don't launch a privileged helper for unplugged idle monitoring.
                if (!battery.wired && !store.pending()) {
                    sessionRecovered = true
                    publish("Unplugged; ASUS controls charging", battery, store)
                    return@withLock
                }
                val observed = AsusChargingBackend.observe(identity).value(grant.endpoint)
                check(observed != null) { "Native charging control unreadable" }
                // Recover durable ownership before admitting new mutations after a process restart or an uncertain write.
                if (store.pending() && (!sessionRecovered || uncertainWrite || !ownedInProcess)) {
                    if (observed == 1) AsusChargingBackend.set(grant.endpoint, 1, 0, identity)
                    store.pending(false)
                    ownedInProcess = false; uncertainWrite = false; sessionRecovered = true
                    lastWrite = SystemClock.elapsedRealtime()
                    publish("Previous bypass request released; awaiting next observation", battery, store)
                    return@withLock
                }
                sessionRecovered = true
                if (store.pending() && observed == 0) {
                    store.pending(false); ownedInProcess = false
                    // Native firmware/user changed our request. Do not fight another owner.
                    store.save(config.copy(enabled = false, boost = false))
                    publish("Native override detected; automation paused", battery, store)
                    return@withLock
                }
                if (!store.pending() && observed == 1) {
                    publish("Native bypass already requested externally; Hail will not override it", battery, store)
                    return@withLock
                }
                if (!grant.validated && !store.pending()) {
                    publish("Experimental ASUS selector not validated; automation locked", battery, store)
                    return@withLock
                }
                // The privileged read above may take seconds. Recheck the cable, charge and temperature.
                battery = BatteryReading.read(context)
                val action = ChargingPolicy.decide(config.enabled, battery.wired, battery.percent,
                    config.range, config.mode, config.boost, store.pending(), battery.healthy,
                    config.startWithinRange)
                when (action) {
                    ChargingAction.ENABLE -> {
                        // Rate-limit activation only; release is never delayed by the activation cooldown.
                        if (lastWrite != 0L && SystemClock.elapsedRealtime() - lastWrite < 60_000) {
                            publish("Waiting for charging transition cooldown", battery, store)
                            return@withLock
                        }
                        recentCurrent.clear()
                        store.pending(true); uncertainWrite = true
                        AsusChargingBackend.set(grant.endpoint, 0, 1, identity)
                        uncertainWrite = false; ownedInProcess = true
                        if (config.startWithinRange) store.save(config.copy(startWithinRange = false))
                        lastWrite = SystemClock.elapsedRealtime()
                        publish("Native bypass request read back; measuring current", battery, store)
                    }
                    ChargingAction.RELEASE -> {
                        uncertainWrite = true
                        AsusChargingBackend.set(grant.endpoint, 1, 0, identity)
                        store.pending(false); uncertainWrite = false; ownedInProcess = false
                        lastWrite = SystemClock.elapsedRealtime()
                        publish("Hail request released; ASUS controls charging", battery, store)
                    }
                    ChargingAction.HOLD -> {
                        val evidence = currentEvidence(battery, store.pending() && ownedInProcess)
                        if (store.pending() && ChargingCurrentQualification.sustainedDischarge(recentCurrent.map { it.second })) {
                            // The charger may be unable to sustain the load. Release our request and
                            // require an explicit restart, preventing repeated bypass cycling.
                            store.save(config.copy(enabled = false, boost = false, startWithinRange = false))
                            uncertainWrite = true
                            AsusChargingBackend.set(grant.endpoint, 1, 0, identity)
                            store.pending(false); uncertainWrite = false; ownedInProcess = false
                            lastWrite = SystemClock.elapsedRealtime()
                            publish("Sustained battery discharge; Hail request released and automation paused", battery, store)
                            return@withLock
                        }
                        publish(if (store.pending()) "Native request read back; $evidence (power path unverified)"
                            else if (!battery.healthy) "Temperature unavailable/outside policy; ASUS controls charging"
                            else "Normal ASUS charging policy", battery, store)
                    }
                }
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (error: Exception) {
                // Never replay an uncertain enable. Recovery first on the next authorized observation.
                if (store.pending()) {
                    uncertainWrite = true
                    // An ambiguous mutation requires restoration and explicit re-enable.
                    try {
                        store.save(store.config().copy(enabled = false, boost = false, startWithinRange = false))
                    } catch (failure: Exception) {
                        com.aistra.hail.utils.HLog.e(failure)
                        publish("Restoration pending. Could not save the pause. Verify charging in ASUS settings.", battery, store)
                        return@withLock
                    }
                }
                val detail = (error.message ?: error.javaClass.simpleName).take(240)
                publish(if (store.pending()) "Charging control uncertain — restoration pending: $detail"
                    else "Charging control unavailable; no bypass claimed: $detail", battery, store)
            }
        }
    }
}
