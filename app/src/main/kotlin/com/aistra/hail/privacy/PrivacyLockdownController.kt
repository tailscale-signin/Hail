package com.aistra.hail.privacy

import android.content.Context
import android.os.Build
import android.os.PowerManager
import android.os.SystemClock
import com.aistra.hail.app.AppManager
import com.aistra.hail.app.HailData
import com.aistra.hail.firewall.firewall.ForegroundTaskProbe
import com.aistra.hail.firewall.privacy.PrivacyEnforcementCoordinator
import com.aistra.hail.firewall.utils.AppKey
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

data class PrivacyLockdownResult(val requested: Boolean, val verified: Int, val pending: Int, val message: String?)

/** Coordinates only selected apps and only mutations owned by this operation. */
object PrivacyLockdownController {
    private val lock = Mutex()
    internal const val SOURCE = "privacy_lockdown"
    @Volatile internal var evidence = PrivacyLockdownResult(false, 0, 0, null)
        private set
    @Volatile private var evidenceKeys = emptySet<String>()
    @Volatile private var checkedAt = -1L
    internal const val EVIDENCE_TTL_MS = 30_000L
    internal fun invalidateEvidence() {
        checkedAt = -1L
        evidence = evidence.copy(verified = 0, pending = evidence.pending + evidence.verified)
        evidenceKeys = emptySet()
    }
    internal fun currentEvidence(context: Context): PrivacyLockdownResult {
        val value = evidence
        if (!value.requested || value.verified == 0) return value
        val current = PrivacyEnforcementCoordinator.verifiedLockdownKeys(context).mapTo(hashSetOf(), AppKey::packageOf)
        val fresh = SystemClock.elapsedRealtime() - checkedAt
        return if (checkedAt >= 0 && fresh in 0..EVIDENCE_TTL_MS && current.containsAll(evidenceKeys)) value
        else value.copy(verified = 0, pending = value.pending + value.verified,
            message = "Lockdown needs fresh verification. Recheck saved protection to confirm its current state.")
    }

    suspend fun activate(context: Context, protectedForeground: Set<String>? = null): PrivacyLockdownResult =
        withContext(Dispatchers.IO) { lock.withLock {
            if (!PrivacyAutomationPolicy.mayToggleLockdown(Build.VERSION.SDK_INT, requested = false)) {
                val saved = PrivacyLockdownStore.read(context)
                return@withLock publish(PrivacyLockdownResult(saved.requested, 0,
                    if (saved.requested) saved.freezeRecovery.size else saved.releaseRecovery.size,
                    "Starting lockdown requires Android 13 or later."))
            }
            var record = PrivacyLockdownStore.read(context)
            if (!record.requested) {
                if (record.releaseRecovery.isNotEmpty() || PrivacyEnforcementCoordinator.trackedLockdownKeys(context).isNotEmpty()) {
                    val previous = releaseLocked(context)
                    if (previous.pending > 0) return@withLock previous
                }
                val foreground = protectedForeground ?: ForegroundTaskProbe.query(context)?.let { setOf(AppKey.packageOf(it)) }
                    ?: return@withLock publish(PrivacyLockdownResult(false, 0, 0,
                        "The foreground app could not be verified. Connect a supported backend and try again."))
                val eligible = PrivacyAutomationSafety.eligible(context, PrivacyAutomationSafety.selected(), foreground)
                require(eligible.size <= 8192) { "Too many lockdown targets" }
                val identities = eligible.mapNotNull { pkg -> PrivacyAutomationSafety.identity(context, pkg)?.let { pkg to it } }.toMap()
                if (identities.isEmpty()) return@withLock publish(PrivacyLockdownResult(false, 0, 0,
                    "No eligible selected apps. Whitelisted, critical, foreground and active apps are excluded."))
                record = PrivacyLockdownStore.update(context) {
                    LockdownLedger(requested = true, mode = HailData.workingMode,
                        targets = identities.keys, identities = identities)
                }
            }
            applyLocked(context, record, protectedForeground)
        } }

    suspend fun release(context: Context): PrivacyLockdownResult = withContext(Dispatchers.IO) {
        lock.withLock { releaseLocked(context) }
    }

    suspend fun recover(context: Context): PrivacyLockdownResult = withContext(Dispatchers.IO) { lock.withLock {
        if (Build.VERSION.SDK_INT < 30) return@withLock evidence
        val record = PrivacyLockdownStore.read(context)
        if (record.requested) applyLocked(context, record, null) else releaseLocked(context)
    } }

    private suspend fun applyLocked(context: Context, initial: LockdownLedger,
                                    protectedForeground: Set<String>?): PrivacyLockdownResult {
        val review = initial.reviewInstallations(initial.targets) { PrivacyAutomationSafety.installation(context, it) }
        val changedIdentity = review.changed
        if (changedIdentity.isNotEmpty()) {
            PrivacyEnforcementCoordinator.releaseLockdown(context,
                changedIdentity.mapTo(linkedSetOf()) { PrivacyAutomationSafety.key(context, it) })
            PrivacyLockdownStore.update(context) { it.forget(changedIdentity) }
        }
        var record = PrivacyLockdownStore.read(context)
        if (record.targets.isEmpty()) {
            val cleanup = PrivacyEnforcementCoordinator.releaseLockdown(context, PrivacyEnforcementCoordinator.trackedLockdownKeys(context))
            PrivacyLockdownStore.update(context) { LockdownLedger() }
            return publish(PrivacyLockdownResult(false, 0, cleanup.failed.size,
                "No original lockdown applications remain installed."))
        }
        // Attempt network protection first. A failed backend remains visibly partial; freeze can still reduce exposure.
        val network = PrivacyEnforcementCoordinator.acquireLockdown(context,
            (record.targets intersect review.matching).mapTo(linkedSetOf()) { PrivacyAutomationSafety.key(context, it) })
        val foreground = protectedForeground ?: ForegroundTaskProbe.query(context)?.let { setOf(AppKey.packageOf(it)) }
        val eligible = if (foreground == null) emptySet()
            else PrivacyAutomationSafety.eligible(context, record.freezeRecovery intersect review.matching, foreground)
        if (eligible.isNotEmpty()) {
            val result = AppManager.changeFrozen(eligible, true, includeLabel = false, mode = record.mode,
                source = SOURCE, trace = null, installedOnly = true,
                admissionCheck = { admitted(context, eligible, freezing = true) && !PrivacyAutomationSafety.busy(context) },
                refreshAdmission = { safeToFreezeNow(context, eligible, protectedForeground) },
                beforeApply = { batch, newlyChanged ->
                    requireOriginalInstallations(context, batch)
                    PrivacyLockdownStore.update(context) { it.enlist(newlyChanged) }
                })
            val confirmed = eligible.filterTo(linkedSetOf()) { result.reachedTarget(it, true) }
            PrivacyLockdownStore.update(context) { it.applied(confirmed) }
        }
        record = PrivacyLockdownStore.read(context)
        val frozen = readFrozen(record.targets - record.overrides, record.mode)
        val verified = frozen intersect network.verified.mapTo(linkedSetOf(), AppKey::packageOf)
        val pending = (record.targets - record.overrides) - verified
        val restriction = if (record.mode.endsWith(HailData.SUSPEND))
            "Suspension restricts app interaction; it does not prove background execution has stopped." else null
        val networkFailure = network.failed.values.firstOrNull()?.lineSequence()?.firstOrNull()?.take(180)?.trimEnd('.')
        return publish(PrivacyLockdownResult(true, verified.size, pending.size,
            when {
                networkFailure != null -> "$networkFailure. Network protection remains partial." +
                    if (foreground == null) " Automatic freezing was deferred because the foreground app could not be verified." else ""
                foreground == null -> "Foreground observation is unavailable; network recovery ran and automatic freezing was deferred."
                pending.isNotEmpty() -> "Some app restrictions are pending. Active and whitelisted apps are not re-frozen."
                else -> restriction
            }), verified)
    }

    private suspend fun releaseLocked(context: Context): PrivacyLockdownResult {
        if (!PrivacyLockdownStore.hasRecord(context) && PrivacyEnforcementCoordinator.trackedLockdownKeys(context).isEmpty())
            return publish(PrivacyLockdownResult(false, 0, 0, null))
        var record = PrivacyLockdownStore.update(context) { it.copy(requested = false) }
        val review = record.reviewInstallations(record.releaseRecovery) { PrivacyAutomationSafety.installation(context, it) }
        if (review.changed.isNotEmpty()) record = PrivacyLockdownStore.update(context) { it.forget(review.changed) }
        val releases = record.releaseRecovery intersect review.matching
        if (releases.isNotEmpty()) {
            if (record.mode.endsWith(HailData.STOP)) {
                // Android clears force-stop only when the user opens an app. Ending lockdown never opens apps.
                PrivacyLockdownStore.update(context) { it.released(releases) }
            } else {
                val result = AppManager.changeFrozen(releases, false, includeLabel = false, mode = record.mode,
                    source = SOURCE, trace = null, installedOnly = true,
                    admissionCheck = { admitted(context, releases, freezing = false) },
                    beforeApply = { batch, _ -> requireOriginalInstallations(context, batch) })
                // A backend miss may be transient. Only the identity review above can retire
                // a missing/replaced installation without affirmative release evidence.
                val completed = releases.filterTo(linkedSetOf()) { result.reachedTarget(it) }
                PrivacyLockdownStore.update(context) { it.released(completed) }
            }
        }
        // Network-only partial operations must be released even when no freeze receipt exists.
        val network = PrivacyEnforcementCoordinator.releaseLockdown(context, PrivacyEnforcementCoordinator.trackedLockdownKeys(context))
        record = PrivacyLockdownStore.read(context)
        val remaining = record.releaseRecovery.size + network.failed.size
        if (remaining == 0) PrivacyLockdownStore.update(context) { LockdownLedger() }
        return publish(PrivacyLockdownResult(false, 0, remaining,
            if (remaining > 0) "Some lockdown-owned changes are still being released. Reconnect the backend and recheck."
            else if (record.mode.endsWith(HailData.STOP)) "Lockdown ended. Stopped apps stay stopped until you open them." else null))
    }

    private fun admitted(context: Context, packages: Set<String>, freezing: Boolean): Boolean {
        val current = PrivacyLockdownStore.read(context)
        return if (freezing) current.permitsFreeze(packages) else current.permitsRelease(packages)
    }

    private suspend fun safeToFreezeNow(context: Context, packages: Set<String>,
                                        protectedForeground: Set<String>?): Boolean {
        // Other app mutations may have held the gate while the user changed focus or exclusions.
        val foreground = if (protectedForeground == null)
            ForegroundTaskProbe.query(context)?.let { setOf(AppKey.packageOf(it)) } ?: return false
        else {
            if (context.getSystemService(PowerManager::class.java)?.isInteractive != false) return false
            protectedForeground
        }
        return PrivacyAutomationSafety.eligible(context, packages, foreground).containsAll(packages)
    }

    private fun requireOriginalInstallations(context: Context, packages: Set<String>) {
        // A replacement installation can arrive while this operation waits for another mutation.
        // Check only the batch about to be written, avoiding repeated whole-inventory lookups.
        val current = PrivacyLockdownStore.read(context)
        check(packages.all { it in current.identities && PrivacyAutomationSafety.identity(context, it) == current.identities[it] }) {
            "An app installation changed while lockdown was queued. Recovery will recheck its identity."
        }
    }

    private fun readFrozen(packages: Set<String>, mode: String): Set<String> = packages.filterTo(linkedSetOf()) { pkg ->
        val record = com.aistra.hail.utils.HPackages.findForUser(pkg)
        record?.installed == true && AppManager.state(record, mode) == com.aistra.hail.app.AppInfo.State.FROZEN
    }
    private fun publish(result: PrivacyLockdownResult, verifiedKeys: Set<String> = emptySet()) = result.also {
        evidenceKeys = verifiedKeys.toSet()
        checkedAt = SystemClock.elapsedRealtime()
        evidence = it
    }
}
