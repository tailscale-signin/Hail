package com.aistra.hail.rog.power

import android.content.Context
import android.hardware.display.DisplayManager
import android.os.Build
import android.os.PowerManager
import android.view.Display
import com.aistra.hail.rog.RogPowerControls
import com.aistra.hail.rog.RogNativeMode
import com.aistra.hail.utils.ShizukuConnection
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

internal enum class DisplaySaving { EXTREME, ADAPTIVE }

/**
 * Coordinates device-wide settings with a reversible, firmware-qualified ASUS selector.
 */
internal object UnifiedPowerEngine {
    private val lock = Mutex()
    data class Result(val messages: List<String>, val pending: Int)
    private const val ABSENT = "<absent>"
    private const val NATIVE = "asus_sys_mode"
    private const val QUALIFICATION = "hail_asus_mode_qualification"

    fun nativeQualified(context: Context): Boolean =
        RogPowerControls.nativeProfileAvailable &&
            context.getSharedPreferences(QUALIFICATION, Context.MODE_PRIVATE)
                .getString("fingerprint", null) == Build.FINGERPRINT

    private fun qualify(context: Context, enabled: Boolean) {
        val edit = context.getSharedPreferences(QUALIFICATION, Context.MODE_PRIVATE).edit()
        if (enabled) edit.putString("fingerprint", Build.FINGERPRINT) else edit.remove("fingerprint")
        check(edit.commit()) { "Could not save ASUS qualification" }
    }

    private suspend fun confirmNative(mode: RogNativeMode) {
        repeat(2) {
            delay(750)
            check(RogPowerControls.nativeModeState().mode == mode) {
                "ASUS did not confirm ${mode.label} across all mode indicators"
            }
        }
    }

    /** Test the captured selector on this firmware, restoring it even on failure. */
    suspend fun qualifyNative(context: Context): String = lock.withLock {
        check(RogPowerControls.nativeProfileAvailable) { "Unsupported ASUS firmware or Shizuku session" }
        val journal = PowerOwnershipJournal(context)
        check(journal.read().none { it.key == NATIVE }) { "Resolve pending ASUS restoration first" }
        check(RogPowerControls.nativeModeState().mode == RogNativeMode.DYNAMIC) {
            "Select Dynamic in ASUS settings before testing"
        }
        val session = ShizukuConnection.state.value
        val uid = requireNotNull(session.uid)
        check(read(context, NATIVE) == "9")
        qualify(context, false)
        BatteryRecoveryWork.sync(context, true, null, System.currentTimeMillis())
        journal.save(journal.read() + PowerLease(NATIVE, "9", "11", Build.FINGERPRINT, uid, session.generation))
        try {
            write(context, NATIVE, "11")
            confirmNative(RogNativeMode.ULTRA_DURABLE)
        } finally {
            withContext(NonCancellable) {
                val messages = mutableListOf<String>()
                release(context, journal, messages, setOf(NATIVE))
                check(journal.read().none { it.key == NATIVE }) {
                    "ASUS restoration pending: ${messages.joinToString()}"
                }
            }
        }
        confirmNative(RogNativeMode.DYNAMIC)
        qualify(context, true)
        "ASUS selector and restoration confirmed. Verify the native profile and battery behavior on the device."
    }

    suspend fun disableNative(context: Context): String = lock.withLock {
        qualify(context, false)
        val journal = PowerOwnershipJournal(context)
        val messages = mutableListOf<String>()
        release(context, journal, messages, setOf(NATIVE))
        if (journal.read().any { it.key == NATIVE }) "ASUS restoration pending: ${messages.joinToString()}"
        else "Automatic ASUS selector disabled"
    }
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
        NATIVE -> {
            check(RogPowerControls.nativeProfileAvailable) { "ASUS firmware or session unavailable" }
            RogPowerControls.command("/system/bin/settings", "--user", "0", "get", "global", NATIVE)
                .takeIf { it in setOf("5", "9", "11") } ?: error("Unknown ASUS selector")
        }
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
                delay(750)
            }
            NATIVE -> {
                check(RogPowerControls.nativeProfileAvailable && value in setOf("9", "11"))
                RogPowerControls.command("/system/bin/settings", "--user", "0", "put", "global", NATIVE, value)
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
                                keys: Set<String>? = null) {
        val session = ShizukuConnection.state.value
        for (lease in journal.read().asReversed().filter { keys == null || it.key in keys }) {
            val observed = try { read(context, lease.key) }
            catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { null }
            when (PowerOwnership.release(lease, observed, Build.FINGERPRINT, session.uid ?: -1)) {
                ReleaseDecision.RESTORE -> try {
                    write(context, lease.key, lease.original)
                    check(read(context, lease.key) == lease.original) { "Restoration readback failed" }
                    if (lease.key == NATIVE) confirmNative(RogNativeMode.DYNAMIC)
                    journal.save(journal.read().filterNot { it.key == lease.key })
                } catch (cancelled: CancellationException) { throw cancelled }
                catch (error: Exception) { messages += "${lease.key}: restoration pending (${error.message})" }
                ReleaseDecision.ALREADY_RESTORED -> try {
                    if (lease.key == NATIVE) confirmNative(RogNativeMode.DYNAMIC)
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
     * A changed target is released before acquiring a new lease. ASUS mode requires a
     * supervised test on the captured firmware. Charging and firewall settings are untouched.
     */
    suspend fun reconcile(context: Context, active: Boolean, screenOn: Boolean, display: DisplaySaving,
                          acquire: Boolean, generation: Long): Result = lock.withLock {
        val journal = PowerOwnershipJournal(context)
        val messages = mutableListOf<String>()
        if (!active || !acquire) {
            release(context, journal, messages)
            return@withLock Result(messages, journal.read().size)
        }
        if (!RogPowerControls.available) return@withLock Result(listOf("Shizuku unavailable"), journal.read().size)
        val supported = if (screenOn) rates(context) else emptyList()
        val desired = linkedMapOf("android_saver" to "1")
        if (nativeQualified(context)) desired[NATIVE] = "11"
        else messages += "ASUS Ultra Durable needs firmware qualification"
        if (supported.isNotEmpty()) {
            val low = supported.first()
            val peak = if (display == DisplaySaving.EXTREME) low else supported.lastOrNull { it <= 60.1f } ?: low
            desired["min_refresh_rate"] = low.toString()
            desired["peak_refresh_rate"] = peak.toString()
        }
        // Release when the display turns off or the selected profile changes.
        val changed = journal.read().filter { desired[it.key] != it.requested }.map { it.key }.toSet()
        if (changed.isNotEmpty()) {
            release(context, journal, messages, changed)
            if (journal.read().any { it.key in changed }) return@withLock Result(messages, journal.read().size)
        }
        val session = ShizukuConnection.state.value
        val uid = session.uid ?: return@withLock Result(listOf("Shizuku identity unavailable"), journal.read().size)
        for ((key, target) in desired) {
            try {
                if (suppressed[key] == generation) { messages += "$key: external change preserved"; continue }
                val existing = journal.read().firstOrNull { it.key == key }
                val before = read(context, key)
                if (existing != null) {
                    check(existing.fingerprint == Build.FINGERPRINT && existing.uid == uid) { "Recovery identity changed" }
                    if (before != target) {
                        suppressed[key] = generation
                        journal.save(journal.read().filterNot { it.key == key })
                        messages += "$key: external change preserved"
                    } else {
                        if (key == NATIVE) check(RogPowerControls.nativeModeState().mode == RogNativeMode.ULTRA_DURABLE) {
                            "ASUS mode indicators disagree"
                        }
                        messages += "$key: requested state read back"
                    }
                    continue
                }
                if (before == target) { messages += "$key: already set externally"; continue }
                if (key == NATIVE) {
                    check(AsusSelectorPolicy.mayAcquire(before, RogPowerControls.nativeModeState().mode)) {
                        "ASUS mode is not Dynamic; preserving the current profile"
                    }
                }
                check(ShizukuConnection.state.value.generation == session.generation) { "Shizuku session changed" }
                val lease = PowerLease(key, before, target, Build.FINGERPRINT, uid, generation)
                journal.save(journal.read() + lease)
                write(context, key, target)
                check(read(context, key) == target) { "Requested state not confirmed" }
                if (key == NATIVE) confirmNative(RogNativeMode.ULTRA_DURABLE)
                messages += "$key: setting read back"
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (error: Exception) {
                messages += "$key: ${error.message ?: "unavailable"}"
                if (key == NATIVE && journal.read().any { it.key == NATIVE }) {
                    qualify(context, false)
                    release(context, journal, messages, setOf(NATIVE))
                }
            }
        }
        if (screenOn) {
            val actual = runCatching {
                context.getSystemService(DisplayManager::class.java)?.getDisplay(Display.DEFAULT_DISPLAY)?.mode?.refreshRate
            }.getOrNull()
            messages += "Reported display mode: ${actual?.let { "$it Hz" } ?: "unknown"}"
        }
        Result(messages, journal.read().size)
    }

    fun hasPending(context: Context) = PowerOwnershipJournal(context).read().isNotEmpty()
}
