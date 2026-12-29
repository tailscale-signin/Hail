package com.aistra.hail.rog.power

import android.content.Context
import android.os.SystemClock
import com.aistra.hail.rog.RogPowerControls
import com.aistra.hail.utils.ShizukuConnection
import kotlinx.coroutines.CancellationException

/** One serial worker. Never hold the foreground coordinator's mutex during an app-op command. */
internal class BackgroundRestrictions {
    private data class Verification(val app: ManagedApp, val paused: Boolean, val session: Long, val at: Long)
    private val verified = mutableMapOf<String, Verification>()
    /** A failed check is repeated after a minute or a change, not on every status update. */
    private val failed = mutableMapOf<String, Verification>()

    data class Result(val changes: Map<ManagedApp, ManagedApp?>, val pending: Int)

    /**
     * Commands run one at a time, so this work must never queue ahead of a power change.
     * [turn] waits for one to finish. One query verifies every unchanged app.
     */
    suspend fun sync(context: Context, apps: List<ManagedApp>, foreground: String?, turn: suspend () -> Unit = {},
                     current: (ManagedApp) -> Boolean): Result {
        val changes = mutableMapOf<ManagedApp, ManagedApp?>()
        var restricted: Set<String>? = null
        var queried = false
        var pending = 0
        apps.map { it.pkg }.toSet().let { verified.keys.retainAll(it); failed.keys.retainAll(it) }
        for (item in apps.sortedBy { it.enabled }) {
            if (!current(item)) continue
            val paused = BatteryExemptionPolicy.active(item.exemptUntil, System.currentTimeMillis(), foreground == item.pkg)
            val session = ShizukuConnection.state.value.generation
            val elapsed = SystemClock.elapsedRealtime()
            val cached = verified[item.pkg]
            if (item.enabled && cached?.app == item && cached.paused == paused &&
                cached.session == session && elapsed - cached.at < 60_000) continue
            verified.remove(item.pkg)
            val refused = failed[item.pkg]
            if (refused != null && refused.app == item && refused.paused == paused &&
                refused.session == session && elapsed - refused.at < 60_000) { pending++; continue }
            failed.remove(item.pkg)
            try {
                turn()
                if (!current(item)) continue
                val resolved = BatterySaverRuntime.resolve(context, item.pkg)
                if (resolved == null) {
                    // Frozen/hidden apps may temporarily disappear from PackageManager.
                    // Never transfer their policy to a different installation.
                    if (!item.enabled && !RogPowerControls.hasRestrictionRecord(context, item.pkg, item.uid, item.installed))
                        changes[item] = null
                    else pending++
                    continue
                }
                if (!item.sameInstall(resolved)) {
                    changes[item] = null
                    continue
                }
                val owns = RogPowerControls.hasRestrictionRecord(context, item.pkg, item.uid, item.installed)
                var next = item
                if (!item.enabled || paused) {
                    if (owns) RogPowerControls.setAppRestriction(context, item, false) { current(item) }
                } else if (item.owned) {
                    if (!owns) {
                        RogPowerControls.setAppRestriction(context, item, true) { current(item) }
                        if (!RogPowerControls.hasRestrictionRecord(context, item.pkg, item.uid, item.installed))
                            next = item.copy(owned = false)
                    } else {
                        if (!queried) { restricted = RogPowerControls.restrictedApps(force = true); queried = true }
                        val mode = if (restricted?.contains(item.pkg) == true) "ignore"
                            else requireNotNull(RogPowerControls.restrictionMode(item.pkg))
                        if (mode != "ignore") {
                            RogPowerControls.setAppRestriction(context, item, false) { current(item) }
                            next = item.copy(owned = false)
                        }
                    }
                }
                if (!current(item)) continue
                if (!next.enabled) changes[item] = null
                else {
                    if (next != item) changes[item] = next
                    verified[item.pkg] = Verification(next, paused, session, elapsed)
                }
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) {
                pending++
                failed[item.pkg] = Verification(item, paused, session, elapsed)
            }
        }
        return Result(changes, pending)
    }
}
