package com.aistra.hail.rog.power

import android.content.Context
import android.hardware.display.DisplayManager
import android.os.Build
import android.os.PowerManager
import android.view.Display
import com.aistra.hail.rog.RogPowerControls
import com.aistra.hail.utils.ShizukuConnection
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

internal enum class DisplaySaving { EXTREME, ADAPTIVE }

/**
 * Coordinates device-wide settings with a reversible, firmware-qualified ASUS selector.
 */
internal object UnifiedPowerEngine {
    private val lock = Mutex()
    data class Result(val messages: List<String>, val pending: Int, val ultraConfirmed: Boolean = false,
                      val xOverride: Boolean = false)
    fun nativeQualified(context: Context): Boolean = AsusModeController.qualified(context)
    fun nativeAutomatic(context: Context): Boolean = AsusModeController.automaticAllowed(context)

    suspend fun enableNative(context: Context): String = lock.withLock { AsusModeController.enableAutomatic(context) }

    suspend fun qualifyNative(context: Context, verifyNative: suspend () -> Boolean): String =
        lock.withLock { AsusModeController.test(context, verifyNative) }

    suspend fun restorePriorNative(context: Context): String = lock.withLock { AsusModeController.restorePrior(context) }

    suspend fun disableNative(context: Context): String = lock.withLock { AsusModeController.disable(context) }

    private val suppressed = mutableMapOf<String, Long>()

    @Suppress("DEPRECATION")
    fun rates(context: Context): List<Float> = runCatching {
        val display = context.getSystemService(DisplayManager::class.java)?.getDisplay(Display.DEFAULT_DISPLAY)
            ?: return emptyList()
        val mode = display.mode
        display.supportedModes.filter { it.physicalWidth == mode.physicalWidth && it.physicalHeight == mode.physicalHeight }
            .map { it.refreshRate }.filter { it.isFinite() && it > 0 }.distinct().sorted()
    }.getOrDefault(emptyList())

    private const val SAVER = "android_saver"
    // An unconfirmed request is not evidence that the user turned Battery Saver off.
    private var saverConfirmed = true
    private var saverFailure: Pair<Long, Int>? = null
    /** This firmware gave up Ultra Durable for Battery Saver in this process. The ASUS mode wins. */
    private var saverDisplacesUltra = false
    @Volatile private var recheckSoon = false

    private fun saverOn(context: Context): Boolean =
        requireNotNull(context.getSystemService(PowerManager::class.java)).isPowerSaveMode

    private suspend fun readDisplay(): Map<String, String> =
        DisplayRateScript.parse(RogPowerControls.shell(DisplayRateScript.read()))

    private suspend fun writeDisplay(changes: Map<String, DisplayRateScript.Change>): Map<String, String> =
        DisplayRateScript.parse(RogPowerControls.shell(DisplayRateScript.write(changes)))

    private suspend fun writeSaver(context: Context, on: Boolean) {
        // A manual request is sticky: Android would turn Battery Saver on again after the next
        // charge or reboot, long after the app was closed. Hail's request is always temporary.
        val script = if (on) "cmd power set-mode 1 || exit 1\nsettings --user 0 put global low_power_sticky 0 || true"
            else "cmd power set-mode 0"
        RogPowerControls.shell(script)
        // Android can acknowledge the command before the power state settles.
        // Require two observed samples, and ask once more if the first request had no effect.
        var matches = 0
        repeat(8) { attempt ->
            delay(500)
            matches = if (saverOn(context) == on) matches + 1 else 0
            if (matches >= 2) return
            if (attempt == 3 && matches == 0) RogPowerControls.shell(script)
        }
        error("Android did not confirm Battery Saver; check charging and native battery settings")
    }

    /** While charging, set-mode is ignored but a sticky request would still return after unplugging. */
    private suspend fun clearStickySaver() {
        RogPowerControls.shell("""
            set -e
            if [ "${'$'}(settings --user 0 get global low_power_sticky)" = 1 ]; then
                settings --user 0 put global low_power_sticky 0
            fi
            [ "${'$'}(settings --user 0 get global low_power_sticky)" != 1 ]
        """.trimIndent())
    }

    private fun PowerOwnershipJournal.forget(vararg keys: String) = save(read().filterNot { it.key in keys })

    /** An external change relinquishes ownership without overwriting it. Restore the display first: it is visible. */
    private suspend fun release(context: Context, journal: PowerOwnershipJournal, messages: MutableList<String>,
                                keys: Set<String>? = null) {
        val leases = journal.read().filter { it.key !in AsusModeController.keys && (keys == null || it.key in keys) }
        releaseDisplay(journal, messages, leases.filter { it.key in DisplayRateScript.keys })
        val saver = leases.firstOrNull { it.key == SAVER } ?: return
        try {
            when (PowerOwnership.release(saver, if (saverOn(context)) "1" else "0")) {
                ReleaseDecision.RESTORE -> writeSaver(context, false)
                ReleaseDecision.ALREADY_RESTORED -> if (RogPowerControls.onExternalPower(context)) clearStickySaver()
                else -> messages += "$SAVER: external change preserved"
            }
            journal.forget(SAVER)
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (error: Exception) { messages += "$SAVER: restoration pending (${error.message})" }
    }

    private suspend fun releaseDisplay(journal: PowerOwnershipJournal, messages: MutableList<String>, leases: List<PowerLease>) {
        if (leases.isEmpty()) return
        try {
            val observed = readDisplay()
            val restore = linkedMapOf<String, DisplayRateScript.Change>()
            for (lease in leases) {
                val current = observed[lease.key]
                when (PowerOwnership.release(lease, current)) {
                    ReleaseDecision.RESTORE -> restore[lease.key] = DisplayRateScript.Change(requireNotNull(current), lease.original)
                    ReleaseDecision.ALREADY_RESTORED -> journal.forget(lease.key)
                    ReleaseDecision.EXTERNAL_CHANGE -> {
                        journal.forget(lease.key)
                        messages += "${lease.key}: external change preserved"
                    }
                    ReleaseDecision.UNKNOWN -> messages += "${lease.key}: restoration pending"
                }
            }
            if (restore.isEmpty()) return
            val after = writeDisplay(restore)
            for ((key, change) in restore) {
                if (after[key]?.let { PowerOwnership.same(it, change.target) } == true) journal.forget(key)
                else messages += "$key: restoration pending (readback failed)"
            }
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (error: Exception) { messages += "Display limit restoration pending (${error.message})" }
    }

    /** A charger event can move both Android's and ASUS's own state without any user action. */
    fun powerSourceChanged() = AsusModeController.powerSourceChanged()

    /**
     * Settings observers and screen, power and Shizuku events wake the coordinator immediately.
     * Poll quickly only while a restoration or a retry can still make progress.
     */
    fun recheckDelay(context: Context): Long =
        if (recheckSoon && RogPowerControls.available && hasPending(context)) 10_000L else 60_000L

    /**
     * A changed target is released before acquiring a new lease. ASUS selectors are
     * restricted to the captured firmware. Charging and firewall settings are untouched.
     */
    suspend fun reconcile(context: Context, active: Boolean, screenOn: Boolean, display: DisplaySaving,
                          acquire: Boolean, generation: Long, stillActive: () -> Boolean = { true },
                          onUltra: () -> Unit = {}): Result = lock.withLock {
        recheckSoon = true
        val journal = PowerOwnershipJournal(context)
        val messages = mutableListOf<String>()
        suspend fun stop(xOverride: Boolean = false): Result {
            // Restore Android/display settings before waiting for the OEM selector.
            release(context, journal, messages)
            messages += AsusModeController.reconcile(context, false, acquire, generation).messages
            val left = journal.read()
            recheckSoon = left.any { it.key !in AsusModeController.keys } ||
                left.isNotEmpty() && !AsusModeController.waitingForXMode
            return Result(messages, left.size, xOverride = xOverride)
        }
        if (!active || !acquire || !stillActive()) return@withLock stop()
        if (!RogPowerControls.available) return@withLock Result(listOf("Shizuku unavailable"), journal.read().size)
        val selectors = AsusModeController.observe()
        if (selectors?.xModeSelected == true) {
            messages += "ASUS X Mode takes priority"
            return@withLock stop(xOverride = true)
        }
        val supported = if (screenOn) rates(context) else emptyList()
        val desired = linkedMapOf<String, String>()
        if (supported.isNotEmpty()) {
            val low = supported.first()
            val peak = if (display == DisplaySaving.EXTREME) low else supported.lastOrNull { it <= 60.1f } ?: low
            desired["min_refresh_rate"] = low.toString()
            desired["peak_refresh_rate"] = peak.toString()
        }
        val session = ShizukuConnection.state.value
        val uid = session.uid ?: return@withLock Result(listOf("Shizuku identity unavailable"), journal.read().size)
        var saverRequested = false
        // Set when Android's request, not the user, can explain a changed ASUS pair.
        var androidBaseline: Long? = null

        fun saverAllowed(): Boolean = suppressed[SAVER] != generation && !saverDisplacesUltra &&
            (saverFailure?.takeIf { it.first == generation }?.second ?: 0) < 2

        /**
         * Ultra Durable can turn Battery Saver on by itself. Record that as Hail's request before it
         * happens; otherwise it looks like the user's choice and keeps the mode on after the app closes.
         */
        fun expectSaver() {
            if (!saverAllowed() || saverOn(context) || RogPowerControls.onExternalPower(context) ||
                journal.read().any { it.key == SAVER }) return
            journal.save(journal.read() + PowerLease(SAVER, "0", "1", Build.FINGERPRINT, uid, generation))
            saverConfirmed = false
        }

        suspend fun requestSaver() {
            val owned = journal.read().any { it.key == SAVER }
            when (PowerOwnership.saverStep(owned, saverOn(context), RogPowerControls.onExternalPower(context), saverConfirmed)) {
                SaverStep.HELD -> { saverConfirmed = true; messages += "$SAVER: requested state read back" }
                SaverStep.ALREADY_ON -> messages += "$SAVER: already set externally"
                SaverStep.CHARGING -> {
                    if (owned) { clearStickySaver(); journal.forget(SAVER) }
                    messages += "Android keeps Battery Saver off while charging; Hail requests it again after unplugging"
                }
                SaverStep.EXTERNAL_OFF -> {
                    suppressed[SAVER] = generation
                    journal.forget(SAVER)
                    messages += "$SAVER: external change preserved"
                }
                SaverStep.REQUEST -> {
                    if (saverDisplacesUltra) {
                        if (owned) journal.forget(SAVER)
                        messages += "Battery Saver left off: ASUS replaces Ultra Durable when it turns on"
                        return
                    }
                    if (suppressed[SAVER] == generation) { messages += "$SAVER: external change preserved"; return }
                    val failures = saverFailure?.takeIf { it.first == generation }?.second ?: 0
                    if (failures >= 2) {
                        if (owned) journal.forget(SAVER)
                        messages += "$SAVER: not confirmed by Android; reopen the app to try again"
                        return
                    }
                    if (!stillActive()) return
                    val baseline = AsusModeController.beforeAndroidSaver(context, selectors)
                    check(ShizukuConnection.state.value == session) { "Shizuku session changed" }
                    if (!owned) journal.save(journal.read() + PowerLease(SAVER, "0", "1", Build.FINGERPRINT, uid, generation))
                    androidBaseline = baseline ?: session.generation.takeIf { AsusModeController.owns(context) }
                    saverRequested = true
                    saverConfirmed = false
                    try {
                        writeSaver(context, true)
                        saverConfirmed = true
                        saverFailure = null
                    } catch (error: Exception) {
                        if (error !is CancellationException) saverFailure = generation to failures + 1
                        throw error
                    } finally {
                        // Android can change the ASUS pair even if its own confirmation times out.
                        if (baseline != null) {
                            try { AsusModeController.afterAndroidSaver(context, baseline) }
                            catch (cancelled: CancellationException) { throw cancelled }
                            catch (error: Exception) { messages += "ASUS selector readback unavailable: ${error.message}" }
                        }
                    }
                    messages += "$SAVER: setting read back"
                }
            }
        }

        suspend fun requestDisplay() {
            if (desired.isEmpty()) return
            val observed = readDisplay()
            val leases = journal.read().associateBy { it.key }
            val changes = linkedMapOf<String, DisplayRateScript.Change>()
            for ((key, target) in desired) {
                val before = observed[key]
                when {
                    suppressed[key] == generation -> messages += "$key: external change preserved"
                    before == null -> messages += "$key: unavailable"
                    leases[key] != null && !PowerOwnership.same(before, target) -> {
                        suppressed[key] = generation
                        journal.forget(key)
                        messages += "$key: external change preserved"
                    }
                    leases[key] != null -> messages += "$key: requested state read back"
                    PowerOwnership.same(before, target) -> messages += "$key: already set externally"
                    else -> changes[key] = DisplayRateScript.Change(before, target)
                }
            }
            if (changes.isEmpty() || !stillActive()) return
            check(ShizukuConnection.state.value == session) { "Shizuku session changed" }
            journal.save(journal.read() + changes.map { (key, change) ->
                PowerLease(key, change.expected, change.target, Build.FINGERPRINT, uid, generation)
            })
            val after = writeDisplay(changes)
            for ((key, change) in changes) messages += if (after[key]?.let { PowerOwnership.same(it, change.target) } == true)
                "$key: setting read back" else "$key: requested state not confirmed"
        }

        suspend fun attempt(label: String, block: suspend () -> Unit) {
            try { block() }
            catch (cancelled: CancellationException) { throw cancelled }
            catch (error: Exception) { messages += "$label: ${error.message ?: "unavailable"}" }
        }

        suspend fun requestNative(observed: AsusSelectorPolicy.Selectors?,
                                  attempts: Int = AsusSelectorPolicy.MAX_ATTEMPTS): AsusModeController.Decision =
            AsusModeController.reconcile(context, true, acquire, generation, stillActive,
                androidBaseline = androidBaseline, observed = observed, attempts = attempts)

        // Ultra Durable is what the user asked for, and each command can take over a second here.
        // Request it before Battery Saver and the display limit; they used to delay it by 10 to 30 seconds.
        if (!stillActive()) return@withLock stop()
        if (AsusModeController.requesting(context, selectors, generation)) expectSaver()
        // If Battery Saver is still to come, one attempt is enough: it is repeated in full afterwards.
        val saverFollows = !saverConfirmed && journal.read().any { it.key == SAVER }
        var native = requestNative(selectors, if (saverFollows) 1 else AsusSelectorPolicy.MAX_ATTEMPTS)
        if (native.xOverride || !stillActive() || ShizukuConnection.state.value != session)
            return@withLock stop(native.xOverride)
        // Do not make the user wait for the remaining settings to learn that the mode is on.
        if (native.ultraConfirmed) onUltra()
        attempt(SAVER) { requestSaver() }
        if (!stillActive() || ShizukuConnection.state.value != session) return@withLock stop()
        if (saverRequested) {
            // Android's change can move the ASUS pair, or be what a refused request was waiting for.
            val held = native.ultraConfirmed
            AsusModeController.androidSaverChanged(generation)
            native = requestNative(null)
            if (held && !native.ultraConfirmed && !native.xOverride && stillActive() && ShizukuConnection.state.value == session &&
                AsusModeController.owns(context).not() && journal.read().any { it.key == SAVER }) {
                saverDisplacesUltra = true
                release(context, journal, messages, setOf(SAVER))
                AsusModeController.androidSaverChanged(generation)
                native = requestNative(null)
            }
        }
        messages += native.messages
        if (!RogPowerControls.nativeProfileAvailable) {
            messages += "ASUS Ultra Durable unavailable for this firmware or Shizuku session"
        }
        if (native.xOverride || !stillActive() || ShizukuConnection.state.value != session)
            return@withLock stop(native.xOverride)
        val changed = journal.read().filter {
            it.key in DisplayRateScript.keys && desired[it.key]?.let { target -> PowerOwnership.same(target, it.requested) } != true
        }.map { it.key }.toSet()
        if (changed.isNotEmpty()) release(context, journal, messages, changed)
        val pendingDisplay = journal.read().any { it.key in changed }
        if (!pendingDisplay) {
            if (!stillActive()) return@withLock stop()
            attempt("Display limit") { requestDisplay() }
        }
        if (!stillActive() || ShizukuConnection.state.value != session) return@withLock stop()
        if (screenOn) {
            val actual = runCatching {
                context.getSystemService(DisplayManager::class.java)?.getDisplay(Display.DEFAULT_DISPLAY)?.mode?.refreshRate
            }.getOrNull()
            val requested = desired["peak_refresh_rate"]?.toFloatOrNull()
            messages += "Reported display mode: ${actual?.let { "$it Hz" } ?: "unknown"}"
            if (requested != null && actual != null && actual > requested + 0.5f) {
                messages += "Display is above the requested limit; Android or ASUS may override it"
            }
        }
        // Holding confirmed settings needs no fast polling; it used to start several processes every 10 seconds.
        recheckSoon = pendingDisplay || !saverConfirmed || !native.ultraConfirmed && AsusModeController.canRetry(context, generation)
        Result(messages, journal.read().size, ultraConfirmed = native.ultraConfirmed)
    }

    fun hasPending(context: Context) = PowerOwnershipJournal(context).read().isNotEmpty()
}

