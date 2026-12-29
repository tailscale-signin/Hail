package com.aistra.hail.rog.power

import android.content.Context
import android.os.Build
import android.provider.Settings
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
    const val GAME = "asus_gamemode"
    val keys = setOf(GLOBAL, SYSTEM)
    private const val SAMPLE_INTERVAL_MS = 400L
    private const val SAVER_REACTION_MS = 6_000L
    private const val PREFS = "hail_asus_mode_qualification"
    private const val VERSION = "paired-selectors-v2"
    private var restoreRetryAt = 0L
    private val activationRetry = AsusSelectorPolicy.ActivationRetry()
    private val readback = AsusSelectorPolicy.UltraReadback()
    private val reversion = AsusSelectorPolicy.PowerSourceReversion()
    /** Hail's record is kept during X Mode, because ASUS returns to the profile that preceded it. */
    private var interruptedByXMode = false
    /** True only while a complete X Mode is selected, so nothing can be restored yet. */
    @Volatile var waitingForXMode = false
        private set
    private class XModeSelected : IllegalStateException("ASUS X Mode takes priority")
    private fun activationBlocked(generation: Long) =
        activationRetry.blocked(generation, android.os.SystemClock.elapsedRealtime())
    private fun activationFailed(generation: Long, external: Boolean = false) =
        activationRetry.failed(generation, android.os.SystemClock.elapsedRealtime(), external)

    fun canRetry(context: Context, generation: Long): Boolean =
        automaticAllowed(context) && !activationRetry.exhausted(generation)

    fun powerSourceChanged() = reversion.changed(android.os.SystemClock.elapsedRealtime())

    /** Hail turned Battery Saver on. A refused ASUS request can be repeated now, and a late reversion once. */
    fun androidSaverChanged(generation: Long) {
        activationRetry.conditionsChanged(generation)
        reversion.changed(android.os.SystemClock.elapsedRealtime(), SAVER_REACTION_MS)
    }

    fun qualified(context: Context): Boolean = RogPowerControls.nativeProfileAvailable &&
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).let {
            it.getString("fingerprint", null) == Build.FINGERPRINT && it.getString("version", null) == VERSION
        }

    // The captured AI2501 firmware has known paired selectors. Automatic use is
    // reversible and remains separate from physical profile verification.
    fun automaticAllowed(context: Context): Boolean = RogPowerControls.nativeProfileAvailable &&
        !context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean("disabled", false)

    fun enableAutomatic(context: Context): String {
        check(RogPowerControls.nativeProfileAvailable) { "Unsupported firmware or Shizuku" }
        check(context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().remove("disabled").commit())
        activationRetry.reset()
        return "Automatic ASUS selector control enabled"
    }

    private fun qualify(context: Context, enabled: Boolean) {
        val edit = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
        if (enabled) edit.putString("fingerprint", Build.FINGERPRINT).putString("version", VERSION).remove("disabled")
        else edit.remove("fingerprint").remove("version")
        check(edit.commit()) { "Could not save ASUS qualification" }
    }

    /**
     * Reading the settings in Hail's own process is immediate, while a Shizuku command can take
     * a second or more on this phone. Android may hide a vendor setting from apps, so anything
     * short of a complete reading falls back to the command.
     */
    private fun readDirectly(): AsusSelectorPolicy.Selectors? = runCatching {
        val resolver = com.aistra.hail.HailApp.app.contentResolver
        AsusSelectorPolicy.Selectors(
            Settings.Global.getString(resolver, GLOBAL)?.trim()?.toIntOrNull(),
            Settings.System.getString(resolver, SYSTEM)?.trim()?.toIntOrNull(),
            Settings.Global.getString(resolver, GAME)?.trim()?.toIntOrNull()
        ).takeIf { it.global != null && it.system != null && it.game != null }
    }.getOrNull()

    private suspend fun read(): AsusSelectorPolicy.Selectors {
        check(RogPowerControls.nativeProfileAvailable) { "ASUS firmware or Shizuku unavailable" }
        return readDirectly()
            ?: AsusSelectorScript.parse(RogPowerControls.shell(AsusSelectorScript.read())).singleOrNull()
            ?: error("ASUS selectors could not be read")
    }

    private suspend fun samples(): List<AsusSelectorPolicy.Selectors> {
        check(RogPowerControls.nativeProfileAvailable) { "ASUS firmware or Shizuku unavailable" }
        val direct = mutableListOf<AsusSelectorPolicy.Selectors>()
        while (direct.size < AsusSelectorScript.SAMPLES_PER_CONFIRMATION) {
            direct += readDirectly() ?: break
            if (direct.size < AsusSelectorScript.SAMPLES_PER_CONFIRMATION) delay(SAMPLE_INTERVAL_MS)
        }
        if (direct.size == AsusSelectorScript.SAMPLES_PER_CONFIRMATION) return direct
        return AsusSelectorScript.parse(RogPowerControls.shell(AsusSelectorScript.samples(), 8_000L))
            .ifEmpty { error("ASUS selectors could not be read") }
    }

    /** One read for a whole pass. Android saving can still work when the pair is unreadable. */
    suspend fun observe(): AsusSelectorPolicy.Selectors? {
        if (!RogPowerControls.nativeProfileAvailable) return null
        return try { read() }
        catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) { null }
    }

    /** Require three consecutive samples. Count a fresh preflight sample when available. */
    private suspend fun awaitMode(
        context: Context,
        mode: RogNativeMode,
        stillActive: () -> Boolean = { true },
        allowed: ((AsusSelectorPolicy.Selectors) -> Boolean)? = null,
        timeoutMs: Long = 15_000L,
        first: AsusSelectorPolicy.Selectors? = null,
        rewritable: Boolean = false
    ): Boolean {
        var last = first
        val stability = AsusSelectorPolicy.Confirmation()
        if (first != null) stability.sample(first.mode == mode)
        return withTimeoutOrNull(timeoutMs) {
            var confirmed = false
            var misses = 0
            while (!confirmed) {
                check(stillActive()) { "Foreground policy ended" }
                val observed = samples()
                check(stillActive()) { "Foreground policy ended" }
                for (current in observed) {
                    if (current.xModeSelected) throw XModeSelected()
                    if (current != last) AsusModeTrace.record(context, "Readback $current")
                    last = current
                    check(!current.xModePossible) { "X Mode or unknown game state takes priority: $current" }
                    check(allowed == null || allowed(current)) { "External ASUS settings changed: $current" }
                    // Every sample is checked, so a late reversion in the same batch is not missed.
                    confirmed = stability.sample(current.mode == mode)
                }
                misses = if (observed.none { it.mode == mode }) misses + 1 else 0
                // ASUS put the pair back. Writing it again helps; waiting out the timeout does not.
                if (rewritable && misses >= 2) return@withTimeoutOrNull false
            }
            true
        } == true
    }

    private suspend fun confirm(context: Context, mode: RogNativeMode, stillActive: () -> Boolean = { true }) {
        check(awaitMode(context, mode, stillActive)) { "ASUS did not confirm ${mode.label}" }
    }

    /** Bounded evidence for the standard debug export. Never performs a settings write. */
    suspend fun exportEvidence(context: Context, includeIdentifiers: Boolean): org.json.JSONObject {
        val runtime = BatterySaverRuntime.state.value
        val session = ShizukuConnection.state.value
        val live = if (!RogPowerControls.nativeProfileAvailable) null else try { read() }
            catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { null }
        val trace = AsusModeTrace.read(context).let {
            if (includeIdentifiers) it else it.replace(Regex("""[A-Za-z][A-Za-z0-9_]*(?:\.[A-Za-z0-9_]+)+"""), "<redacted>")
        }
        return org.json.JSONObject().apply {
            put("schema", 1)
            put("fingerprint", Build.FINGERPRINT)
            put("firmwareSupported", com.aistra.hail.charging.AsusGlobalModeProfile.supports(Build.FINGERPRINT))
            put("shizukuReady", session.ready)
            put("shizukuUid", session.uid ?: org.json.JSONObject.NULL)
            put("sessionGeneration", session.generation)
            put("automaticAllowed", automaticAllowed(context))
            put("userVerified", qualified(context))
            put("followAndroid", runtime.followAndroid)
            put("androidSaver", runtime.androidSaver ?: org.json.JSONObject.NULL)
            put("globalPolicy", runtime.global)
            put("powerRequested", runtime.powerRequested)
            put("ultraSelectorsConfirmed", runtime.ultraConfirmed)
            put("managedAppCount", runtime.apps.count { it.enabled })
            put("pendingSettings", runtime.pending)
            put("liveSelectors", if (live == null) org.json.JSONObject.NULL else org.json.JSONObject().apply {
                put("global", live.global ?: org.json.JSONObject.NULL)
                put("system", live.system ?: org.json.JSONObject.NULL)
                put("game", live.game ?: org.json.JSONObject.NULL)
                put("mode", live.mode?.label ?: org.json.JSONObject.NULL)
            })
            put("trace", trace)
            put("hardwarePowerVerified", false)
        }
    }

    suspend fun diagnosticReport(context: Context): String {
        val session = ShizukuConnection.state.value
        val live = try { read().toString() }
        catch (cancelled: CancellationException) { throw cancelled }
        catch (error: Exception) { "Unavailable: ${error.message}" }
        val services = try {
            RogPowerControls.command("/system/bin/sh", "-c", """
                /system/bin/service list 2>/dev/null |
                    grep -Ei 'asus|rog|gamecenter|power.?mode|performance' | head -n 60
                /system/bin/cmd -l 2>/dev/null |
                    grep -Ei 'asus|rog|gamecenter|power.?mode|performance' | head -n 60
                true
            """.trimIndent()).take(5000).ifBlank { "No matching services visible" }
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (error: Exception) { "Unavailable: ${error.message}" }
        val runtime = BatterySaverRuntime.state.value
        return listOf(
            "Hail ASUS mode diagnostics",
            "Firmware: ${Build.FINGERPRINT}",
            "Shizuku ready=${session.ready} uid=${session.uid} generation=${session.generation}",
            "Firmware supported=${RogPowerControls.nativeProfileAvailable} qualified=${qualified(context)}",
            "Live selectors: $live",
            "Visible ASUS mode-related services:\n$services",
            "Exported mode activities: ${runCatching { RogPowerControls.nativeModeScreens(context).joinToString { it.component.flattenToShortString() }.ifBlank { "none found" } }.getOrElse { "Unavailable: ${it.message}" }}",
            "Managed apps: ${runtime.apps.count { it.enabled }}; selected foreground=${runtime.apps.any { it.enabled && it.pkg == runtime.foreground }}",
            "Global saving=${runtime.global}; pending settings=${runtime.pending}",
            "Runtime: ${runtime.message}",
            "Recent Hail events (Unix milliseconds):",
            AsusModeTrace.read(context)
        ).joinToString("\n")
    }

    /**
     * ASUS may rewrite the first selector when the second is changed. The script re-reads
     * before each write, and the pair is retried in either direction. Never replace
     * X Mode or a value outside the recorded transition.
     */
    private suspend fun converge(
        context: Context, from: RogNativeMode, to: RogNativeMode,
        stillActive: () -> Boolean = { true }, restoring: Boolean = false,
        preflight: AsusSelectorPolicy.Selectors? = null, attempts: Int = AsusSelectorPolicy.MAX_ATTEMPTS
    ) {
        val allowed: (AsusSelectorPolicy.Selectors) -> Boolean = { it.permits(from.id, to.id) }
        for (attempt in 1..attempts) {
            var matching = preflight?.takeIf { attempt == 1 && it.mode == to }
            if (matching == null) {
                check(stillActive()) { "Foreground policy ended" }
                check(RogPowerControls.nativeProfileAvailable) { "ASUS firmware or Shizuku unavailable" }
                AsusModeTrace.record(context, "${if (restoring) "Restore" else "Write"} selectors=${to.id}; attempt $attempt")
                val observed = AsusSelectorScript.parse(RogPowerControls.shell(AsusSelectorScript.transition(from.id, to.id)))
                if (observed.any { it.xModeSelected }) throw XModeSelected()
                val current = observed.lastOrNull() ?: error("ASUS selectors could not be read")
                check(allowed(current)) { "ASUS mode changed; preserving external control: $current" }
                check(stillActive()) { "Foreground policy ended" }
                matching = current.takeIf { it.mode == to }
            }
            // Allow ASUS to settle or revert before deciding that the pair did not hold.
            if (awaitMode(context, to, stillActive, allowed, first = matching, rewritable = true)) return
            AsusModeTrace.record(context, "ASUS ${if (restoring) "restoration" else "transition"} attempt $attempt did not settle")
            if (attempt < attempts) delay(500L * attempt)
        }
        error("ASUS did not confirm ${to.label} after $attempts attempt(s)")
    }

    /** Journal both values before the first write. Partial transitions can be recovered. */
    private suspend fun transition(context: Context, from: RogNativeMode, to: RogNativeMode,
                                   stillActive: () -> Boolean = { true },
                                   preflight: AsusSelectorPolicy.Selectors? = null,
                                   attempts: Int = AsusSelectorPolicy.MAX_ATTEMPTS) {
        check(from in setOf(RogNativeMode.DYNAMIC, RogNativeMode.ULTRA_DURABLE) &&
            to in setOf(RogNativeMode.DYNAMIC, RogNativeMode.ULTRA_DURABLE) && from != to)
        if (preflight == null && to == RogNativeMode.ULTRA_DURABLE) prepareMobileManager(context)
        val current = preflight ?: read()
        if (current.xModeSelected) throw XModeSelected()
        check(current.mode == from) { "ASUS mode changed before transition" }
        check(stillActive()) { "Foreground policy ended" }
        AsusModeTrace.record(context, "Request ${from.label} -> ${to.label}")
        val session = ShizukuConnection.state.value
        val uid = requireNotNull(session.uid)
        val journal = PowerOwnershipJournal(context)
        check(journal.read().none { it.key in keys }) { "ASUS recovery is pending" }
        journal.save(journal.read() + keys.map {
            PowerLease(it, from.id.toString(), to.id.toString(), Build.FINGERPRINT, uid, session.generation)
        })
        val activeSession = {
            stillActive() && ShizukuConnection.state.value.let { it.uid == uid && it.generation == session.generation }
        }
        converge(context, from, to, activeSession, attempts = attempts)
        AsusModeTrace.record(context, "Selectors confirmed: ${to.label}")
    }

    /** ASUS may depend on Mobile Manager, but only the selector readback decides whether the request worked. */
    private suspend fun prepareMobileManager(context: Context) {
        try { AsusPowerProtection.ensureEnabled(context) }
        catch (cancelled: CancellationException) { throw cancelled }
        catch (error: Exception) { AsusModeTrace.record(context, "Mobile Manager: ${error.message}") }
    }

    /** Hail holds, or is about to hold, Ultra Durable. Battery Saver changes then follow from its request. */
    fun requesting(context: Context, observed: AsusSelectorPolicy.Selectors?, generation: Long): Boolean =
        automaticAllowed(context) && observed?.mode == RogNativeMode.DYNAMIC && !activationBlocked(generation)

    fun owns(context: Context): Boolean = PowerOwnershipJournal(context).read().any { it.key in keys }

    private fun forget(journal: PowerOwnershipJournal) {
        journal.save(journal.read().filterNot { it.key in keys })
        restoreRetryAt = 0L
        interruptedByXMode = false
        waitingForXMode = false
    }

    /**
     * Selector values are only known for the captured firmware. After a system update they no
     * longer authorize a write, and the old record would otherwise stay pending forever.
     */
    private fun retireOldFirmware(context: Context, journal: PowerOwnershipJournal, messages: MutableList<String>) {
        if (journal.read().none { it.key in keys && it.fingerprint != Build.FINGERPRINT }) return
        forget(journal)
        messages += "ASUS firmware changed. If Ultra Durable is still selected, choose Dynamic in ASUS settings"
        AsusModeTrace.record(context, messages.last())
    }

    /**
     * Restore only recorded values. A manually selected X Mode always wins, including
     * during a partial transition. Keep the journal if the state is ambiguous.
     */
    suspend fun restore(context: Context, messages: MutableList<String>, force: Boolean = false) {
        readback.reset()
        val journal = PowerOwnershipJournal(context)
        retireOldFirmware(context, journal, messages)
        val leases = journal.read().filter { it.key in keys }
        if (leases.isEmpty()) return
        if (!force && android.os.SystemClock.elapsedRealtime() < restoreRetryAt) {
            messages += "ASUS restoration waiting for retry"
            return
        }
        try {
            check(RogPowerControls.nativeProfileAvailable) { "Shizuku unavailable" }
            val session = ShizukuConnection.state.value
            val original = leases.first().original.toIntOrNull()
            val requested = leases.first().requested.toIntOrNull()
            check(original in setOf(9, 11) && requested in setOf(9, 11) &&
                leases.all { it.original == original.toString() && it.requested == requested.toString() })
            val current = read()
            if (current.xModePossible) {
                if (current.mode == RogNativeMode.X_MODE) {
                    // Keep the record. Dropping it left the phone in Ultra Durable when X Mode ended.
                    if (!interruptedByXMode) AsusModeTrace.record(context, "Manual X Mode preserved; recovery resumes when it ends")
                    interruptedByXMode = true
                    waitingForXMode = true
                    messages += "Manual X Mode preserved; Hail restores the earlier profile when it ends"
                } else {
                    waitingForXMode = false
                    messages += "ASUS recovery waiting for stable mode"
                }
                return
            }
            waitingForXMode = false
            if (current.otherProfile(original, requested)) {
                if (samples().all { it == current }) {
                    forget(journal)
                    messages += "Another ASUS profile was selected; Hail left it unchanged"
                    AsusModeTrace.record(context, "ASUS profile ${current.global} selected outside Hail; recovery record released")
                } else messages += "ASUS recovery waiting for stable mode"
                return
            }
            check(current.permits(original, requested)) {
                "External ASUS settings changed"
            }
            val mode = requireNotNull(RogNativeMode.entries.firstOrNull { it.id == original })
            val previous = requireNotNull(RogNativeMode.entries.firstOrNull { it.id == requested })
            converge(context, previous, mode, {
                RogPowerControls.nativeProfileAvailable && ShizukuConnection.state.value.let {
                    it.uid == session.uid && it.generation == session.generation
                }
            }, restoring = true, preflight = current)
            forget(journal)
            AsusModeTrace.record(context, "Restored ${mode.label}")
            messages += "ASUS restored to ${mode.label}"
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (error: Exception) {
            restoreRetryAt = android.os.SystemClock.elapsedRealtime() + 8_000L
            messages += "ASUS restoration pending: ${error.message}"
            AsusModeTrace.record(context, messages.last())
        }
    }

    suspend fun test(context: Context, verifyNative: suspend () -> Boolean): String {
        AsusModeTrace.record(context, "Native selector test requested")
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
            confirm(context, RogNativeMode.ULTRA_DURABLE)
        } catch (error: Exception) {
            AsusModeTrace.record(context, "Native selector test failed: ${error.message}")
            throw error
        } finally {
            withContext(NonCancellable) {
                val messages = mutableListOf<String>()
                restore(context, messages, force = true)
                check(PowerOwnershipJournal(context).read().none { it.key in keys }) {
                    "ASUS restoration pending: ${messages.joinToString()}"
                }
            }
        }
        confirm(context, RogNativeMode.DYNAMIC)
        qualify(context, true)
        activationRetry.reset()
        AsusModeTrace.record(context, "Native selector test verified")
        return "ASUS selectors restored to Dynamic. Native profile confirmed by you."
    }

    /** Offer explicit recovery of a test invalidated only by the old baseline loop. */
    fun canRestorePrior(context: Context): Boolean {
        if (!RogPowerControls.nativeProfileAvailable || qualified(context)) return false
        val events = AsusModeTrace.read(context).lineSequence().map { it.substringAfter(' ', "") }.toList()
        val verified = events.indexOfLast { it == "Native selector test verified" }
        if (verified < 0) return false
        val after = events.drop(verified + 1)
        return after.any { it.startsWith("ASUS baseline transition failed:") } &&
            after.none { it.startsWith("Native selector test") || it.startsWith("Qualification failed:") ||
                it.startsWith("ASUS transition failed:") || it == "Automatic ASUS profile disabled" }
    }

    suspend fun restorePrior(context: Context): String {
        check(canRestorePrior(context)) { "No eligible previous verification" }
        check(PowerOwnershipJournal(context).read().none { it.key in keys }) { "Resolve pending ASUS restoration first" }
        check(read().mode == RogNativeMode.DYNAMIC) { "Select Dynamic in ASUS settings first" }
        confirm(context, RogNativeMode.DYNAMIC)
        qualify(context, true)
        activationRetry.reset()
        restoreRetryAt = 0L
        AsusModeTrace.record(context, "Previous native verification restored")
        return "Previous ASUS verification restored"
    }

    suspend fun disable(context: Context): String {
        qualify(context, false)
        check(context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putBoolean("disabled", true).commit())
        AsusModeTrace.record(context, "Automatic ASUS profile disabled")
        val messages = mutableListOf<String>()
        restore(context, messages, force = true)
        return messages.joinToString().ifEmpty { "Automatic ASUS profile disabled" }
    }

    data class Decision(val messages: List<String>, val xOverride: Boolean = false, val ultraConfirmed: Boolean = false)

    /** Android Battery Saver may itself change the ASUS selectors. */
    fun beforeAndroidSaver(context: Context, observed: AsusSelectorPolicy.Selectors?): Long? {
        if (!automaticAllowed(context) || PowerOwnershipJournal(context).read().any { it.key in keys }) return null
        return if (observed?.mode == RogNativeMode.DYNAMIC) ShizukuConnection.state.value.generation else null
    }

    /** Record a known paired or partial change immediately following our Android request. */
    suspend fun afterAndroidSaver(context: Context, session: Long?) {
        if (session == null || !automaticAllowed(context) || ShizukuConnection.state.value.generation != session) return
        recordAndroidChange(context, session, read(), immediate = true)
    }

    private fun recordAndroidChange(context: Context, baseline: Long, observed: AsusSelectorPolicy.Selectors,
                                    immediate: Boolean) {
        val session = ShizukuConnection.state.value
        if (!AsusSelectorPolicy.changedByAndroid(baseline, session.generation, observed, immediate)) return
        val uid = session.uid ?: return
        val journal = PowerOwnershipJournal(context)
        if (journal.read().any { it.key in keys }) return
        journal.save(journal.read() + keys.map {
            PowerLease(it, "9", "11", Build.FINGERPRINT, uid, baseline)
        })
        AsusModeTrace.record(context, "Recorded ASUS selectors changed by Android Battery Saver")
    }

    suspend fun reconcile(context: Context, active: Boolean, acquire: Boolean, generation: Long,
                          stillActive: () -> Boolean = { true }, androidBaseline: Long? = null,
                          observed: AsusSelectorPolicy.Selectors? = null,
                          attempts: Int = AsusSelectorPolicy.MAX_ATTEMPTS): Decision {
        val messages = mutableListOf<String>()
        val journal = PowerOwnershipJournal(context)
        retireOldFirmware(context, journal, messages)
        // Upgrade a single-selector lease created by the previous adapter.
        val legacy = journal.read().filter { it.key in keys }
        if (legacy.size == 1 && legacy.first().key == GLOBAL) {
            val old = legacy.first()
            journal.save(journal.read() + old.copy(key = SYSTEM))
        }
        if (!acquire || !RogPowerControls.nativeProfileAvailable) {
            readback.reset()
            // The record is still pending; do not let a stale X Mode observation slow its recovery.
            waitingForXMode = false
            if (legacy.isNotEmpty()) messages += "ASUS restoration requires Shizuku"
            return Decision(messages)
        }
        if (!active || !automaticAllowed(context) || !stillActive()) {
            // A disabled policy cannot retain or resume a previous partial transition.
            restore(context, messages)
            if (active && !automaticAllowed(context)) messages += "Automatic ASUS selector control disabled"
            return Decision(messages)
        }

        val session = ShizukuConnection.state.value
        val valid = {
            stillActive() && RogPowerControls.nativeProfileAvailable && ShizukuConnection.state.value.let {
                it.uid == session.uid && it.generation == session.generation
            }
        }
        fun confirmed(owned: Boolean): Decision {
            check(valid()) { "Foreground policy ended or Shizuku session changed" }
            readback.confirmed(session.generation)
            return Decision(listOf(if (owned) "ASUS Ultra Durable selectors confirmed"
                else "ASUS Ultra Durable selectors confirmed (externally set)"), ultraConfirmed = true)
        }
        try {
            prepareMobileManager(context)
            val current = observed ?: read()
            val verified = readback.stillConfirmed(session.generation, current)
            if (current.xModeSelected) throw XModeSelected()
            if (current.xModePossible) return Decision(listOf("ASUS game selector unavailable; native mode unchanged"))
            if (!valid()) return Decision(listOf("Foreground policy ended or Shizuku session changed"))

            // Android can update only one selector after the immediate post-command check.
            // A complete Ultra pair appearing later may be manual. Never take ownership of it here.
            if (androidBaseline != null) recordAndroidChange(context, androidBaseline, current, immediate = false)
            if (interruptedByXMode) {
                // ASUS chose Dynamic after X Mode. Nothing is left to restore, and this is not a refusal of Ultra Durable.
                if (current.mode == RogNativeMode.DYNAMIC) forget(journal)
                interruptedByXMode = false
                waitingForXMode = false
                AsusModeTrace.record(context, "X Mode ended; $current")
            }
            val pending = journal.read().filter { it.key in keys }
            val owned = AsusSelectorPolicy.ownsUltra(pending, keys, Build.FINGERPRINT, session.uid)
            val blocked = activationBlocked(generation)
            // An Android-induced change may settle back to Dynamic before the first
            // explicit ASUS request, and once after a charger or Battery Saver change.
            // Later Dynamic changes remain user overrides.
            val charger = owned && current.mode == RogNativeMode.DYNAMIC && androidBaseline != session.generation &&
                reversion.available(android.os.SystemClock.elapsedRealtime())
            val resume = AsusSelectorPolicy.canResume(active, owned, current, blocked,
                freshAndroidRequest = androidBaseline == session.generation || charger)
            if (current.mode == RogNativeMode.ULTRA_DURABLE && !resume && (pending.isEmpty() || owned)) {
                if (!verified) {
                    check(awaitMode(context, RogNativeMode.ULTRA_DURABLE, valid, first = current)) {
                        "ASUS Ultra Durable selectors did not settle"
                    }
                }
                return confirmed(owned)
            }
            if (resume || pending.isEmpty() && AsusSelectorPolicy.shouldAcquire(active, current.mode, blocked)) {
                try {
                    if (charger) {
                        reversion.consume()
                        AsusModeTrace.record(context, "A charger or Battery Saver change reverted the ASUS profile; requesting it once more")
                    }
                    if (resume) {
                        converge(context, RogNativeMode.DYNAMIC, RogNativeMode.ULTRA_DURABLE, valid, preflight = current)
                        AsusModeTrace.record(context, "Selectors confirmed: Ultra Durable")
                    } else {
                        transition(context, RogNativeMode.DYNAMIC, RogNativeMode.ULTRA_DURABLE, valid, current, attempts)
                    }
                    return confirmed(owned = true)
                } catch (cancelled: CancellationException) { throw cancelled }
                catch (manual: XModeSelected) { throw manual }
                catch (error: Exception) {
                    if (valid()) activationFailed(generation)
                    messages += "ASUS transition stopped: ${error.message}"
                    AsusModeTrace.record(context, messages.last())
                    restore(context, messages)
                }
            } else if (pending.isNotEmpty()) {
                if (current.mode == RogNativeMode.DYNAMIC && owned) {
                    activationFailed(generation, external = true)
                    messages += "External Dynamic mode preserved for this session"
                }
                restore(context, messages)
            } else if (current.mode == RogNativeMode.DYNAMIC && blocked) {
                messages += "ASUS activation paused after a failure or external change; retry after cooldown or reopen the app"
            } else if (current.otherProfile(9, 11)) {
                messages += "Another ASUS profile is selected. Choose Dynamic to let Hail request Ultra Durable"
            } else if (current.mode == null) {
                messages += "ASUS selectors disagree or are unavailable: $current; no mode change requested"
            }
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (manual: XModeSelected) {
            readback.reset()
            messages += "ASUS X Mode takes priority"
            return Decision(messages, xOverride = true)
        }
        catch (error: Exception) {
            readback.reset()
            // An unavailable ASUS read is not evidence of X Mode. Keep Android saving active.
            messages += "ASUS mode unavailable: ${error.message}"
        }
        return Decision(messages)
    }
}
