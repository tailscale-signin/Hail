package com.aistra.hail.rog.power

import android.content.Context
import android.os.Build
import com.aistra.hail.rog.RogNativeMode
import com.aistra.hail.rog.RogNativeModeProfile
import com.aistra.hail.rog.RogPowerControls
import com.aistra.hail.utils.ShizukuConnection
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Firmware-specific, experimental selector adapter. Called under UnifiedPowerEngine's lock.
 * The game-mode flag is read-only. ASUS can change its selectors independently of Hail.
 */
internal object AsusModeController {
    const val GLOBAL = "asus_sys_mode"
    const val SYSTEM = "asus_power_saver_mode"
    val keys = setOf(GLOBAL, SYSTEM)
    private const val PREFS = "hail_asus_mode_qualification"
    private const val VERSION = "paired-selectors-v2"

    fun qualified(context: Context): Boolean = RogPowerControls.nativeProfileAvailable &&
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).let {
            it.getString("fingerprint", null) == Build.FINGERPRINT && it.getString("version", null) == VERSION
        }

    private fun qualify(context: Context, enabled: Boolean) {
        val edit = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
        if (enabled) edit.putString("fingerprint", Build.FINGERPRINT).putString("version", VERSION)
        else edit.clear()
        check(edit.commit()) { "Could not save ASUS qualification" }
    }

    private suspend fun read(): AsusSelectorPolicy.Selectors {
        check(RogPowerControls.nativeProfileAvailable) { "ASUS firmware or Shizuku unavailable" }
        val script = """
            set -e
            printf 'global='; settings --user 0 get global asus_sys_mode
            printf 'system='; settings --user 0 get system asus_power_saver_mode
            printf 'game='; settings --user 0 get global asus_gamemode
        """.trimIndent()
        val values = RogNativeModeProfile.parseReadback(RogPowerControls.command("/system/bin/sh", "-c", script))
        return AsusSelectorPolicy.Selectors(values["global"]?.toIntOrNull(), values["system"]?.toIntOrNull(), values["game"]?.toIntOrNull())
    }

    private suspend fun confirm(mode: RogNativeMode) {
        repeat(2) {
            delay(750)
            check(read().mode == mode) { "ASUS did not confirm ${mode.label} across both selectors" }
        }
    }

    private suspend fun write(key: String, id: Int) {
        check(key in keys && id in setOf(9, 11))
        val namespace = if (key == GLOBAL) "global" else "system"
        RogPowerControls.command("/system/bin/settings", "--user", "0", "put", namespace, key, id.toString())
    }

    /** Journal both values before the first write. Partial transitions can be recovered. */
    private suspend fun transition(context: Context, from: RogNativeMode, to: RogNativeMode) {
        check(from in setOf(RogNativeMode.DYNAMIC, RogNativeMode.ULTRA_DURABLE) &&
            to in setOf(RogNativeMode.DYNAMIC, RogNativeMode.ULTRA_DURABLE) && from != to)
        check(read().mode == from) { "ASUS mode changed before transition" }
        val session = ShizukuConnection.state.value
        val uid = requireNotNull(session.uid)
        val journal = PowerOwnershipJournal(context)
        check(journal.read().none { it.key in keys }) { "ASUS recovery is pending" }
        journal.save(journal.read() + keys.map {
            PowerLease(it, from.id.toString(), to.id.toString(), Build.FINGERPRINT, uid, session.generation)
        })
        for (key in keys) {
            val current = read()
            check(current.permits(from.id, to.id)) { "ASUS mode changed; preserving external control" }
            check(ShizukuConnection.state.value.let { it.uid == uid && it.generation == session.generation })
            val value = if (key == GLOBAL) current.global else current.system
            if (value != to.id) write(key, to.id)
        }
        confirm(to)
    }

    /**
     * Restore only recorded values. A manually selected X Mode always wins, including
     * during a partial transition. Keep the journal if the state is ambiguous.
     */
    suspend fun restore(context: Context, messages: MutableList<String>) {
        val journal = PowerOwnershipJournal(context)
        val leases = journal.read().filter { it.key in keys }
        if (leases.isEmpty()) return
        try {
            check(RogPowerControls.nativeProfileAvailable) { "Shizuku unavailable" }
            val uid = ShizukuConnection.state.value.uid
            check(leases.all { it.fingerprint == Build.FINGERPRINT && it.uid == uid }) { "Recovery identity changed" }
            val original = leases.first().original.toIntOrNull()
            val requested = leases.first().requested.toIntOrNull()
            check(original in setOf(9, 11) && requested in setOf(9, 11) &&
                leases.all { it.original == original.toString() && it.requested == requested.toString() })
            val current = read()
            if (current.xModePossible) {
                if (current.mode == RogNativeMode.X_MODE) {
                    journal.save(journal.read().filterNot { it.key in keys })
                    messages += "Manual X Mode preserved"
                } else messages += "ASUS recovery waiting for stable mode"
                return
            }
            check(current.permits(original, requested)) {
                "External ASUS settings changed"
            }
            for (key in keys) {
                val now = read()
                check(now.permits(original, requested)) { "ASUS mode changed during restoration" }
                if ((if (key == GLOBAL) now.global else now.system) != original)
                    write(key, requireNotNull(original))
            }
            val mode = requireNotNull(RogNativeMode.entries.firstOrNull { it.id == original })
            confirm(mode)
            journal.save(journal.read().filterNot { it.key in keys })
            messages += "ASUS restored to ${mode.label}"
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (error: Exception) { messages += "ASUS restoration pending: ${error.message}" }
    }

    suspend fun test(context: Context, verifyNative: suspend () -> Boolean): String {
        check(RogPowerControls.nativeProfileAvailable) { "Unsupported firmware or Shizuku session" }
        check(PowerOwnershipJournal(context).read().none { it.key in keys }) {
            "Resolve pending ASUS restoration before testing"
        }
        check(read().mode == RogNativeMode.DYNAMIC) { "Select Dynamic in ASUS settings before testing" }
        qualify(context, false)
        BatteryRecoveryWork.sync(context, true, null, System.currentTimeMillis())
        BatteryRecoveryWork.scheduleSelectorTestRecovery(context)
        try {
            transition(context, RogNativeMode.DYNAMIC, RogNativeMode.ULTRA_DURABLE)
            val verified = withTimeoutOrNull(60_000L) { verifyNative() } == true
            check(verified) { "Native profile verification was not confirmed" }
            confirm(RogNativeMode.ULTRA_DURABLE)
        } finally {
            withContext(NonCancellable) {
                val messages = mutableListOf<String>()
                restore(context, messages)
                check(PowerOwnershipJournal(context).read().none { it.key in keys }) {
                    "ASUS restoration pending: ${messages.joinToString()}"
                }
            }
        }
        confirm(RogNativeMode.DYNAMIC)
        qualify(context, true)
        return "ASUS selectors restored to Dynamic. Native profile confirmed by you."
    }

    suspend fun disable(context: Context): String {
        qualify(context, false)
        val messages = mutableListOf<String>()
        restore(context, messages)
        return messages.joinToString().ifEmpty { "Automatic ASUS profile disabled" }
    }

    data class Decision(val messages: List<String>, val xOverride: Boolean = false)

    suspend fun reconcile(context: Context, active: Boolean, acquire: Boolean): Decision {
        val messages = mutableListOf<String>()
        val journal = PowerOwnershipJournal(context)
        // Upgrade a single-selector lease created by the previous adapter.
        val legacy = journal.read().filter { it.key in keys }
        if (legacy.size == 1 && legacy.first().key == GLOBAL) {
            val old = legacy.first()
            journal.save(journal.read() + old.copy(key = SYSTEM))
        }
        if (!acquire || !RogPowerControls.nativeProfileAvailable) {
            if (journal.read().any { it.key in keys }) messages += "ASUS restoration requires Shizuku"
            return Decision(messages)
        }
        if (!active && !qualified(context) && journal.read().none { it.key in keys }) return Decision(messages)
        try {
            val pending = journal.read().filter { it.key in keys }
            val current = read()
            if (current.xModePossible) {
                if (pending.isNotEmpty()) restore(context, messages)
                messages += "ASUS X Mode takes priority"
                return Decision(messages, xOverride = true)
            }
            if (pending.isNotEmpty()) {
                val keep = active && pending.all { it.original == "9" && it.requested == "11" } &&
                    current.mode == RogNativeMode.ULTRA_DURABLE
                if (keep) return Decision(listOf("ASUS Ultra Durable selectors confirmed"))
                restore(context, messages)
                if (journal.read().any { it.key in keys }) return Decision(messages)
            }
            if (!qualified(context)) return Decision(messages + "ASUS paired selector test required")
            val mode = read().mode
            if (active && mode == RogNativeMode.DYNAMIC) {
                try {
                    transition(context, RogNativeMode.DYNAMIC, RogNativeMode.ULTRA_DURABLE)
                    messages += "ASUS Ultra Durable selectors confirmed"
                } catch (cancelled: CancellationException) { throw cancelled }
                catch (error: Exception) {
                    qualify(context, false)
                    messages += "ASUS transition failed: ${error.message}"
                    restore(context, messages)
                }
            } else if (!active && mode == RogNativeMode.ULTRA_DURABLE) {
                // Dynamic is the configured baseline. A completed baseline change needs no lease.
                try {
                    transition(context, RogNativeMode.ULTRA_DURABLE, RogNativeMode.DYNAMIC)
                    journal.save(journal.read().filterNot { it.key in keys })
                    messages += "ASUS Dynamic selectors confirmed"
                } catch (cancelled: CancellationException) { throw cancelled }
                catch (error: Exception) {
                    qualify(context, false)
                    messages += "ASUS baseline transition failed: ${error.message}"
                    restore(context, messages)
                }
            } else if (mode == null) messages += "ASUS selectors disagree; no mode change requested"
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (error: Exception) {
            messages += "ASUS mode unavailable: ${error.message}"
            return Decision(messages, xOverride = active)
        }
        return Decision(messages)
    }
}
