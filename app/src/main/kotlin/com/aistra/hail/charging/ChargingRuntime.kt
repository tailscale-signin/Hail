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
    /** Strict range for captures and the supervised test. */
    val healthy get() = temperature != null && temperature in 0f..45f
    /** Bypass stops charging, so a warm battery is a reason to keep it. Releasing it at 45 °C added charging heat. */
    val bypassAllowed get() = temperature != null && temperature in 0f..60f
    companion object {
        fun read(context: Context): BatteryReading {
            val battery = context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
            val level = battery?.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) ?: -1
            val scale = battery?.getIntExtra(BatteryManager.EXTRA_SCALE, -1) ?: -1
            val plugged = battery?.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) ?: 0
            val temp = battery?.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, Int.MIN_VALUE)
            val manager = context.getSystemService(BatteryManager::class.java)
            val current = manager?.getIntProperty(BatteryManager.BATTERY_PROPERTY_CURRENT_NOW)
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
        val endpoint: String? = null, val pending: Boolean = false,
        /** Bypass may still be on and Hail cannot check or release it. */
        val attention: Boolean = false)
    private val mutable = MutableStateFlow(Snapshot())
    val state = mutable.asStateFlow()
    private val lock = Mutex()
    private var sessionRecovered = false
    private var ownedInProcess = false
    private var uncertainWrite = false
    private var lastWrite = 0L
    private var requestedAt = 0L
    private var requestSession = -1L
    private var nativeResets = 0
    private var readFailures = 0
    private var writeFailures = 0
    // Counts unplugs. A quick unplug and replug can fall between two observations.
    private val unplugs = java.util.concurrent.atomic.AtomicLong()
    private var wiredSession = -1L
    private var wiredSince = 0L
    private var accessLostAt: Long? = null
    @Volatile var recheckMs = 60_000L
        private set

    fun onPowerDisconnected() { unplugs.incrementAndGet() }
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
        if (!owns || !battery.wired || !battery.bypassAllowed) {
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
    data class ModeTest(val report: String = "Not tested", val passed: Boolean = false)
    private val modeTestMutable = MutableStateFlow(ModeTest())
    val modeTest = modeTestMutable.asStateFlow()
    private var testedIdentity: AsusChargingBackend.Identity? = null
    private var testedEndpoint: ChargingEndpoint? = null
    private var testedPort: String? = null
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
            clearCaptures()
            store.saveQualificationReport("Qualification reset; new captures required")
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

    private fun publish(message: String, battery: BatteryReading?, store: ChargingStore,
                        attention: Boolean = false, recheckAfterMs: Long? = null) {
        if (!store.pending() || battery?.wired != true || !ownedInProcess) recentCurrent.clear()
        recheckMs = recheckAfterMs?.coerceAtLeast(1_000L)
            ?: if (battery?.wired == true || store.pending()) 60_000L else 300_000L
        mutable.value = Snapshot(message, battery, store.grant()?.endpoint?.name, store.pending(), attention)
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
            // An explicit choice starts over, including after a pause for this charger session.
            store.hold(null)
            nativeResets = 0
            writeFailures = 0
        }
        ChargingRecoveryWork.sync(context)
    }

    /**
     * Stage the selector polarity recorded on this exact firmware instead of three manual captures.
     * It grants nothing by itself: the supervised test and the user's confirmation are still required.
     */
    suspend fun stageRecordedProfile(context: Context): String = withContext(Dispatchers.IO) {
        lock.withLock {
            val id = requireNotNull(AsusChargingBackend.identity()) { "Authorized Shizuku required" }
            check(AsusGlobalModeProfile.supports(id.fingerprint)) { "No recorded profile for this firmware" }
            val store = ChargingStore(context)
            store.beginQualification()
            clearCaptures()
            store.qualify(ChargingGrant(AsusGlobalModeProfile.RECORDED_ENDPOINT, id.fingerprint, id.uid))
            store.saveQualificationReport("Recorded AI2501 profile staged: raw 0 = normal, raw 1 = bypass." +
                "\nExperimental native selector only; supervised write/restore test and physical confirmation required.")
            "Recorded profile staged. Run the supervised test; automation remains locked."
        }
    }

    private fun clearCaptures() {
        modeTestMutable.value = ModeTest(); testedIdentity = null; testedEndpoint = null; testedPort = null
        first = null; second = null; qualificationIdentity = null
        firstModes = emptyMap(); secondModes = emptyMap()
        firstEvidence = ""; secondEvidence = ""
        qualificationMutable.value = QualificationProgress()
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
                clearCaptures()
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
            testedIdentity = null; testedEndpoint = null; testedPort = null
            modeTestMutable.value = ModeTest("Testing native selector; restoration required before automation")
            val evidence = mutableListOf("User-declared port: $port; physical port detection unavailable")
            val baseline = mutableListOf<Int?>()
            val bypass = mutableListOf<Int?>()
            // Observe stable normal charging before acquiring durable write ownership.
            try {
                for (index in 0 until 8) {
                    if (index > 0) delay(3_000)
                    val sample = BatteryReading.read(context)
                    evidence += "Normal baseline ${index + 1}: $sample"
                    check(sample.wired && sample.healthy && sample.percent != null && sample.percent in 25..85) {
                        "Power or battery condition changed before test"
                    }
                    check(AsusChargingBackend.observe(id).value(grant.endpoint) == 0) { "Native normal mode changed before test" }
                    baseline += sample.currentMa
                    if (ChargingCurrentQualification.baselineReady(baseline.takeLast(ChargingCurrentQualification.REQUIRED_SAMPLES))) break
                }
                check(ChargingCurrentQualification.baselineReady(baseline.takeLast(ChargingCurrentQualification.REQUIRED_SAMPLES))) {
                    "Normal charging baseline inconclusive; retry with three stable positive current readings (at least 100 mA each). " +
                        "Stay below your ASUS charge limit, because charging stops there."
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
                // Charging current can take several seconds to ramp down after the switch.
                for (index in 0 until 9) {
                    delay(4_000)
                    val sample = BatteryReading.read(context)
                    evidence += "Test sample ${index + 1}: $sample"
                    bypass += sample.currentMa
                    check(sample.wired && sample.healthy && sample.percent != null && sample.percent in 25..85) {
                        "Power or battery condition changed during test"
                    }
                    check(AsusChargingBackend.observe(id).value(grant.endpoint) == 1) { "Native mode changed during test" }
                    if (ChargingCurrentQualification.supportsBypass(
                            baseline.takeLast(ChargingCurrentQualification.REQUIRED_SAMPLES),
                            bypass.takeLast(ChargingCurrentQualification.REQUIRED_SAMPLES))) break
                }
                val settledBaseline = baseline.takeLast(ChargingCurrentQualification.REQUIRED_SAMPLES)
                val settledBypass = bypass.takeLast(ChargingCurrentQualification.REQUIRED_SAMPLES)
                evidence += "Current assessment: " + ChargingCurrentQualification.assessment(settledBaseline, settledBypass)
                accepted = ChargingCurrentQualification.supportsBypass(settledBaseline, settledBypass)
                if (!accepted) failure = "Selector readback alone is insufficient; authorization remains locked. Retry with stable load and power."
            } catch (cancelled: CancellationException) {
                failure = "Test cancelled"
                throw cancelled
            } catch (error: Exception) {
                failure = error.message ?: "Test failed"
            } finally {
                withContext(NonCancellable) {
                    try {
                        AsusChargingBackend.release(grant.endpoint, id)
                        store.pending(false)
                        restored = true
                        evidence += "Original native mode restored: raw=${grant.endpoint.raw(0)}"
                        evidence += "Restored battery: ${BatteryReading.read(context)}"
                    } catch (error: Exception) {
                        uncertainWrite = true
                        evidence += "Restoration pending: ${error.message ?: "unknown"}"
                    }
                    val passed = accepted && restored
                    if (passed) { testedIdentity = id; testedEndpoint = grant.endpoint; testedPort = port }
                    val report = (evidence + listOfNotNull(failure) + listOf(
                        "Settings readback is not electrical bypass proof. Verify ASUS native labels and physical power path before authorizing automation."
                    )).joinToString("\n")
                    modeTestMutable.value = ModeTest(report, passed)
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
                !store.pending() && !store.config().enabled && modeTestMutable.value.passed &&
                testedIdentity == id && testedEndpoint == grant.endpoint && testedPort == port) { "Repeat the supervised test for this port first" }
            check(AsusChargingBackend.observe(id).value(grant.endpoint) == 0) { "Restore the captured normal mode first" }
            store.qualify(grant.copy(validated = true))
            store.saveQualificationReport(store.qualificationReport() + "\nUser confirmed native labels and physical bypass evidence for $port; port detection unavailable, not independently certified.")
            modeTestMutable.value = ModeTest("User-confirmed experimental selector authorized; physical bypass is not independently certified")
        }
    }

    /** Restore normal charging and retire ownership only after the result was read back. */
    private suspend fun release(store: ChargingStore, endpoint: ChargingEndpoint, identity: AsusChargingBackend.Identity) {
        uncertainWrite = true
        AsusChargingBackend.release(endpoint, identity)
        store.pending(false)
        uncertainWrite = false
        ownedInProcess = false
        lastWrite = SystemClock.elapsedRealtime()
    }

    suspend fun tick(context: Context) = withContext(Dispatchers.IO) {
        lock.withLock {
            val store = ChargingStore(context)
            val battery = BatteryReading.read(context)
            var config = store.config()
            val now = SystemClock.elapsedRealtime()
            try {
                if (!battery.wired) {
                    // Each charger session starts clean, as it does in ASUS's own settings.
                    unplugs.incrementAndGet()
                    nativeResets = 0
                    writeFailures = 0
                    store.hold(null)
                } else if (wiredSession != unplugs.get()) {
                    if (wiredSession >= 0) { nativeResets = 0; store.hold(null) }
                    wiredSession = unplugs.get()
                    wiredSince = now
                }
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
                if (store.pending() && !battery.wired && grant != null && grant.fingerprint != android.os.Build.FINGERPRINT) {
                    // This firmware was never qualified, so Hail cannot read the old request. ASUS ends it on
                    // unplug, and keeping it would block a new qualification forever.
                    store.pending(false)
                    ownedInProcess = false; uncertainWrite = false
                }
                val identity = AsusChargingBackend.identity()
                if (grant == null || identity == null || !store.matches(grant, identity)) {
                    recentCurrent.clear()
                    val lostAt = accessLostAt ?: now.also { accessLostAt = it }
                    // No write is in flight here. The request is checked again when access returns.
                    publish(if (store.pending() && battery.wired)
                            "Bypass may still be on, but Hail cannot control it. Reconnect Shizuku, or unplug the charger to return to normal charging"
                        else if (store.pending()) "Unplugged; ASUS returns to normal charging. Hail checks this when Shizuku reconnects"
                        else if (grant == null) "No qualified backend; complete hardware qualification"
                        else if (identity == null) "Authorized ASUS Shizuku session unavailable"
                        else "Firmware or privilege changed; qualification required", battery, store,
                        // A Shizuku restart takes a few seconds and needs no alert.
                        attention = store.pending() && battery.wired && now - lostAt >= 60_000L)
                    return@withLock
                }
                accessLostAt = null
                // Don't launch a privileged helper for unplugged idle monitoring.
                if (!battery.wired && !store.pending()) {
                    sessionRecovered = true
                    publish("Unplugged; ASUS controls charging", battery, store)
                    return@withLock
                }
                val observed = try { AsusChargingBackend.observe(identity).value(grant.endpoint) }
                    catch (cancelled: CancellationException) { throw cancelled }
                    catch (_: Exception) { null }
                if (observed == null) {
                    // A failed read changed nothing, so it must not end the automation or the request.
                    readFailures++
                    publish("ASUS charging mode could not be read; checking again", battery, store,
                        attention = store.pending() && battery.wired && readFailures >= 4,
                        recheckAfterMs = if (readFailures < 4) 10_000L else null)
                    return@withLock
                }
                readFailures = 0
                // Recover durable ownership before admitting new mutations after a process restart or an uncertain write.
                if (store.pending() && (!sessionRecovered || uncertainWrite || !ownedInProcess)) {
                    release(store, grant.endpoint, identity)
                    sessionRecovered = true
                    publish("Previous bypass request released; awaiting next observation", battery, store,
                        recheckAfterMs = 5_000L)
                    return@withLock
                }
                sessionRecovered = true
                if (store.pending() && observed == 0) {
                    store.pending(false); ownedInProcess = false
                    lastWrite = now
                    when (ChargingSession.loss(battery.wired, requestSession == wiredSession, now - requestedAt, nativeResets)) {
                        BypassLoss.UNPLUGGED -> publish("ASUS returned to normal charging after unplugging", battery, store,
                            recheckAfterMs = 5_000L.takeIf { battery.wired })
                        BypassLoss.EARLY_RESET -> {
                            nativeResets++
                            publish("ASUS reset the charging mode after the charger connected; Hail tries once more", battery, store,
                                recheckAfterMs = ChargingSession.COOLDOWN_MS)
                        }
                        BypassLoss.NATIVE_CHANGE -> {
                            // The user or firmware chose another mode. Do not fight it during this session.
                            store.hold(ChargingHold.NATIVE_CHANGE)
                            publish(ChargingHold.NATIVE_CHANGE.message, battery, store)
                        }
                    }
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
                val hold = store.hold()
                if (hold != null && !store.pending()) {
                    publish(hold.message, battery, store)
                    return@withLock
                }
                val action = ChargingPolicy.decide(config.enabled, battery.wired, battery.percent,
                    config.range, config.mode, config.boost, store.pending(), battery.bypassAllowed,
                    config.startWithinRange)
                when (action) {
                    ChargingAction.ENABLE -> {
                        // Rate-limit activation only; release is never delayed by the activation cooldown.
                        val cooldown = if (lastWrite == 0L) 0L else ChargingSession.COOLDOWN_MS - (now - lastWrite)
                        val settling = ChargingSession.SETTLE_MS - (now - wiredSince)
                        if (cooldown > 0 || settling > 0) {
                            publish(if (settling > cooldown) "Charger connected; waiting for ASUS to settle"
                                else "Waiting for charging transition cooldown", battery, store,
                                recheckAfterMs = maxOf(cooldown, settling))
                            return@withLock
                        }
                        recentCurrent.clear()
                        store.pending(true); uncertainWrite = true
                        AsusChargingBackend.set(grant.endpoint, 0, 1, identity)
                        uncertainWrite = false; ownedInProcess = true; writeFailures = 0
                        requestedAt = SystemClock.elapsedRealtime()
                        requestSession = wiredSession
                        if (config.startWithinRange) store.save(config.copy(startWithinRange = false))
                        lastWrite = requestedAt
                        publish("Native bypass request read back; measuring current", battery, store,
                            recheckAfterMs = 15_000L)
                    }
                    ChargingAction.RELEASE -> {
                        release(store, grant.endpoint, identity)
                        publish("Hail request released; ASUS controls charging", battery, store)
                    }
                    ChargingAction.HOLD -> {
                        val evidence = currentEvidence(battery, store.pending() && ownedInProcess)
                        if (store.pending() && ChargingCurrentQualification.sustainedDischarge(recentCurrent.map { it.second })) {
                            // The charger may be unable to sustain the load. Release our request for
                            // this charger session, preventing repeated bypass cycling.
                            store.hold(ChargingHold.DISCHARGE)
                            release(store, grant.endpoint, identity)
                            publish(ChargingHold.DISCHARGE.message, battery, store)
                            return@withLock
                        }
                        publish(if (store.pending()) "Native request read back; $evidence (power path unverified)"
                            else if (!battery.bypassAllowed) "Temperature unavailable/outside policy; ASUS controls charging"
                            else "Normal ASUS charging policy", battery, store)
                    }
                }
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (error: Exception) {
                // Never replay an uncertain enable. Recovery first on the next authorized observation.
                if (store.pending()) {
                    uncertainWrite = true
                    // Stop asking during this charger session once the control keeps failing.
                    if (++writeFailures >= ChargingSession.MAX_WRITE_FAILURES)
                        runCatching { store.hold(ChargingHold.FAILURES) }
                }
                val detail = (error.message ?: error.javaClass.simpleName).take(240)
                publish(if (store.pending()) "Charging control uncertain — restoration pending: $detail"
                    else "Charging control unavailable; no bypass claimed: $detail", battery, store,
                    attention = store.pending() && battery.wired && writeFailures >= ChargingSession.MAX_WRITE_FAILURES,
                    recheckAfterMs = 15_000L.takeIf { store.pending() && writeFailures <= ChargingSession.MAX_WRITE_FAILURES })
            }
        }
    }
}
