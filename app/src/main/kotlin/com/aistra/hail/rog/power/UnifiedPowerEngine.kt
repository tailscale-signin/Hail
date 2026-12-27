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
    private const val ABSENT = "<absent>"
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

    private suspend fun read(context: Context, key: String): String = when (key) {
        "android_saver" -> requireNotNull(context.getSystemService(PowerManager::class.java)).isPowerSaveMode.let { if (it) "1" else "0" }
        "min_refresh_rate", "peak_refresh_rate" -> {
            val value = RogPowerControls.command("/system/bin/settings", "--user", "0", "get", "system", key)
            when {
                value == "null" -> ABSENT
                value.toFloatOrNull()?.let { it.isFinite() && it >= 0 } == true -> value
                else -> error("Cannot read $key")
            }
        }
        else -> error("Unknown power setting")
    }

    private suspend fun write(context: Context, key: String, value: String) {
        when (key) {
            "android_saver" -> {
                require(value == "0" || value == "1")
                RogPowerControls.command("/system/bin/cmd", "power", "set-mode", value)
                // Android can acknowledge the command before the power state settles.
                // Require two observed samples, with a bounded wait for charging restrictions.
                var matches = 0
                repeat(8) {
                    delay(500)
                    matches = if (read(context, key) == value) matches + 1 else 0
                    if (matches >= 2) return
                }
                error("Android did not confirm Battery Saver; check charging and native battery settings")
            }
            "min_refresh_rate", "peak_refresh_rate" -> {
                if (value == ABSENT) RogPowerControls.command("/system/bin/settings", "--user", "0", "delete", "system", key)
                else {
                    require(value.toFloatOrNull()?.let { it.isFinite() && it >= 0 } == true)
                    RogPowerControls.command("/system/bin/settings", "--user", "0", "put", "system", key, value)
                }
            }
            else -> error("Unknown power setting")
        }
    }

    /** Restore in reverse order. An external change relinquishes ownership without overwriting it. */
    private suspend fun release(context: Context, journal: PowerOwnershipJournal, messages: MutableList<String>,
                                keys: Set<String>? = null, retargetGeneration: Long? = null) {
        val session = ShizukuConnection.state.value
        for (lease in journal.read().asReversed().filter {
            it.key !in AsusModeController.keys && (keys == null || it.key in keys)
        }) {
            if (!RogPowerControls.available || session != ShizukuConnection.state.value) {
                messages += "${lease.key}: restoration pending until Shizuku reconnects"
                continue
            }
            val observed = try { read(context, lease.key) }
            catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { null }
            if (session != ShizukuConnection.state.value) {
                messages += "${lease.key}: restoration pending after Shizuku session changed"
                continue
            }
            val decision = PowerOwnership.release(lease, observed, Build.FINGERPRINT, session.uid ?: -1)
            if (retargetGeneration != null && PowerOwnership.preserveOnRetarget(decision)) {
                suppressed[lease.key] = retargetGeneration
            }
            when (decision) {
                ReleaseDecision.RESTORE -> try {
                    write(context, lease.key, lease.original)
                    check(read(context, lease.key) == lease.original) { "Restoration readback failed" }
                    check(ShizukuConnection.state.value == session) { "Shizuku session changed" }
                    journal.save(journal.read().filterNot { it.key == lease.key })
                } catch (cancelled: CancellationException) { throw cancelled }
                catch (error: Exception) { messages += "${lease.key}: restoration pending (${error.message})" }
                ReleaseDecision.ALREADY_RESTORED -> try {
                    journal.save(journal.read().filterNot { it.key == lease.key })
                } catch (cancelled: CancellationException) { throw cancelled }
                catch (error: Exception) { messages += "${lease.key}: restoration pending (${error.message})" }
                ReleaseDecision.EXTERNAL_CHANGE -> {
                    journal.save(journal.read().filterNot { it.key == lease.key })
                    messages += "${lease.key}: external change preserved"
                }
                ReleaseDecision.UNKNOWN, ReleaseDecision.WRONG_DEVICE -> messages += "${lease.key}: restoration pending"
            }
        }
    }

    /**
     * A changed target is released before acquiring a new lease. ASUS selectors are
     * restricted to the captured firmware. Charging and firewall settings are untouched.
     */
    suspend fun reconcile(context: Context, active: Boolean, screenOn: Boolean, display: DisplaySaving,
                          acquire: Boolean, generation: Long, stillActive: () -> Boolean = { true }): Result = lock.withLock {
        val journal = PowerOwnershipJournal(context)
        val messages = mutableListOf<String>()
        suspend fun stop(xOverride: Boolean = false): Result {
            // Restore Android/display settings before waiting for the OEM selector.
            release(context, journal, messages)
            messages += AsusModeController.reconcile(context, false, acquire, generation).messages
            return Result(messages, journal.read().size, xOverride = xOverride)
        }
        if (!active || !acquire || !stillActive()) return@withLock stop()
        if (!RogPowerControls.available) return@withLock Result(listOf("Shizuku unavailable"), journal.read().size)
        if (AsusModeController.observeSelectors()?.xModeSelected == true) {
            messages += "ASUS X Mode takes priority"
            return@withLock stop(xOverride = true)
        }
        val supported = if (screenOn) rates(context) else emptyList()
        val desired = linkedMapOf("android_saver" to "1")
        if (supported.isNotEmpty()) {
            val low = supported.first()
            val peak = if (display == DisplaySaving.EXTREME) low else supported.lastOrNull { it <= 60.1f } ?: low
            desired["min_refresh_rate"] = low.toString()
            desired["peak_refresh_rate"] = peak.toString()
        }
        val session = ShizukuConnection.state.value
        val uid = session.uid ?: return@withLock Result(listOf("Shizuku identity unavailable"), journal.read().size)
        var nativeBaseline: Long? = null
        suspend fun request(key: String, target: String) {
            try {
                if (suppressed[key] == generation) { messages += "$key: external change preserved"; return }
                val existing = journal.read().firstOrNull { it.key == key }
                val before = read(context, key)
                check(ShizukuConnection.state.value == session) { "Shizuku session changed" }
                if (existing != null) {
                    check(existing.fingerprint == Build.FINGERPRINT && existing.uid == uid) { "Recovery identity changed" }
                    if (before != target) {
                        suppressed[key] = generation
                        journal.save(journal.read().filterNot { it.key == key })
                        messages += "$key: external change preserved"
                    } else {
                        messages += "$key: requested state read back"
                    }
                    return
                }
                if (before == target) { messages += "$key: already set externally"; return }
                if (!stillActive()) return
                val lease = PowerLease(key, before, target, Build.FINGERPRINT, uid, generation)
                val baseline = if (key == "android_saver") AsusModeController.beforeAndroidSaver(context) else null
                if (!stillActive()) return
                check(ShizukuConnection.state.value == session) { "Shizuku session changed" }
                journal.save(journal.read() + lease)
                if (key == "android_saver") nativeBaseline = baseline
                try {
                    write(context, key, target)
                } finally {
                    // Android can change the ASUS pair even if its own confirmation times out.
                    if (baseline != null) {
                        try { AsusModeController.afterAndroidSaver(context, baseline) }
                        catch (cancelled: CancellationException) { throw cancelled }
                        catch (error: Exception) { messages += "ASUS selector readback unavailable: ${error.message}" }
                    }
                }
                check(read(context, key) == target) { "Requested state not confirmed" }
                messages += "$key: setting read back"
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (error: Exception) {
                messages += "$key: ${error.message ?: "unavailable"}"
            }
        }

        // Android may set either ASUS selector. Observe it first, then request the native
        // profile before the independently fallible display reads and writes.
        if (!stillActive()) return@withLock stop()
        request("android_saver", "1")
        if (!stillActive() || ShizukuConnection.state.value != session) return@withLock stop()
        val native = AsusModeController.reconcile(context, true, acquire, generation, stillActive,
            androidBaseline = nativeBaseline)
        messages += native.messages
        if (!RogPowerControls.nativeProfileAvailable) {
            messages += "ASUS Ultra Durable unavailable for this firmware or Shizuku session"
        }
        if (native.xOverride || !stillActive() || ShizukuConnection.state.value != session)
            return@withLock stop(native.xOverride)
        val changed = journal.read().filter {
            it.key !in AsusModeController.keys && desired[it.key] != it.requested
        }.map { it.key }.toSet()
        if (changed.isNotEmpty()) release(context, journal, messages, changed, generation)
        val pendingDisplay = journal.read().any { it.key in changed }
        if (!pendingDisplay) for ((key, target) in desired) {
            if (key == "android_saver") continue
            if (!stillActive()) return@withLock stop()
            request(key, target)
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
        // Display commands can outlast a foreground switch or a manual ASUS override.
        // Never publish a stale selector confirmation after those commands complete.
        if (native.ultraConfirmed) {
            val current = AsusModeController.observeSelectors()
            val activeNow = stillActive()
            val sameSession = ShizukuConnection.state.value == session
            if (!AsusSelectorPolicy.confirmedNow(activeNow, true, sameSession, current?.mode)) {
                messages.removeAll(native.messages.toSet())
                if (current?.xModeSelected == true) {
                    messages += "ASUS X Mode takes priority"
                    return@withLock stop(xOverride = true)
                }
                if (!activeNow || !sameSession) return@withLock stop()
                messages += "ASUS selectors changed or became unavailable during display verification"
                return@withLock Result(messages, journal.read().size)
            }
        }
        Result(messages, journal.read().size, ultraConfirmed = native.ultraConfirmed)
    }

    fun hasPending(context: Context) = PowerOwnershipJournal(context).read().isNotEmpty()
}

