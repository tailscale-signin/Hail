package com.aistra.hail.shortcut

enum class BatchStatus { IDLE, RUNNING, PAUSED, COMPLETED, CANCELLED }

/** Only this exact request may be handled by the optional launcher confirmation assistant. */
data class PendingShortcut(
    val batchId: String,
    val requestId: String,
    val packageName: String,
    val label: String,
    val launcherPackage: String,
    val confirmationActivities: Set<String>,
    val requestedAtElapsed: Long,
    val approvalReceived: Boolean = false,
    val confirmationObserved: Boolean = false,
    val automationClicked: Boolean = false,
    val confirmationDismissed: Boolean = false
) {
    /** A successful Add click remains in flight even if the launcher omits its callback. */
    internal val acceptanceObserved: Boolean get() =
        approvalReceived || (confirmationObserved && automationClicked)
}

data class BatchState(
    val initialized: Boolean = false,
    val batchId: String? = null,
    val packages: List<String> = emptyList(),
    val position: Int = 0,
    val added: List<String> = emptyList(),
    val existing: List<String> = emptyList(),
    val skipped: List<String> = emptyList(),
    val status: BatchStatus = BatchStatus.IDLE,
    val automatic: Boolean = false,
    val launcherPackage: String? = null,
    val awaiting: PendingShortcut? = null,
    val message: String? = null
) {
    val active: Boolean get() = status == BatchStatus.RUNNING
    val total: Int get() = packages.size
    val completed: Int get() = position
    val current: String? get() = packages.getOrNull(position)
    val canResume: Boolean get() = status == BatchStatus.PAUSED && current != null

    internal fun advance(outcome: Outcome): BatchState {
        val pkg = current ?: return this
        val next = position + 1
        return copy(
            position = next,
            added = if (outcome == Outcome.ADDED) added + pkg else added,
            existing = if (outcome == Outcome.EXISTING) existing + pkg else existing,
            skipped = if (outcome == Outcome.SKIPPED) skipped + pkg else skipped,
            awaiting = null,
            status = if (next == total) BatchStatus.COMPLETED else status,
            message = null
        )
    }

    internal fun paused(reason: String): BatchState =
        if (status == BatchStatus.CANCELLED || status == BatchStatus.COMPLETED || current == null) this
        else copy(status = BatchStatus.PAUSED, message = reason)

    internal fun recover(reason: String): BatchState = copy(initialized = true).let {
        if (it.active) it.paused(reason) else it
    }

    internal fun matches(batch: String, request: String, pkg: String): Boolean =
        status != BatchStatus.CANCELLED && batchId == batch && awaiting?.let {
            it.batchId == batch && it.requestId == request && it.packageName == pkg && current == pkg
        } == true

    /** Validate at dispatch as well as preparation. Staging may outlive the foreground request. */
    internal fun mayDispatch(request: String, pkg: String, home: String?, unlocked: Boolean,
                             assistantConnected: Boolean): Boolean {
        val pending = awaiting ?: return false
        return active && unlocked && (!automatic || assistantConnected) &&
            home != null && home == launcherPackage && home == pending.launcherPackage &&
            matches(pending.batchId, request, pkg) && !pending.acceptanceObserved && !pending.confirmationDismissed
    }

    internal fun recordApproval(batch: String, request: String, pkg: String): BatchState =
        if (matches(batch, request, pkg)) copy(awaiting = awaiting!!.copy(approvalReceived = true)) else this

    /** Readback is authoritative after approval or an observed, completed confirmation. */
    internal val canCheckPendingPin: Boolean get() = awaiting?.let {
        it.approvalReceived || (it.confirmationDismissed && (!automatic || it.automationClicked))
    } == true

    /** A callback alone can arrive before the launcher finishes its confirmation window. */
    internal fun confirmPinned(pinned: Set<String>): BatchState {
        val pending = awaiting ?: return this
        return if (active && canCheckPendingPin && (!automatic || pending.confirmationDismissed) &&
            pending.packageName == current && pending.packageName in pinned) advance(Outcome.ADDED) else this
    }

    /** A late callback may change approval fields while Resume is reading Android's pin list. */
    internal fun resumeWithPins(expectedBatch: String?, expectedRequest: String?, pinned: Set<String>,
                                skip: Boolean, manual: Boolean, now: Long, retry: Boolean = false,
                                approvedBeforeRead: Boolean = false, clickedBeforeRead: Boolean = false): BatchState {
        if (!canResume || batchId != expectedBatch || awaiting?.requestId != expectedRequest) return this
        val pending = awaiting
        val newAcceptance = pending?.let {
            (it.approvalReceived && !approvedBeforeRead) ||
                (it.confirmationObserved && it.automationClicked && !clickedBeforeRead)
        } == true
        val resumed = copy(status = BatchStatus.RUNNING, message = null, automatic = automatic && !manual)
        return when {
            current in pinned -> resumed.advance(if (pending != null) Outcome.ADDED else Outcome.EXISTING)
            skip -> resumed.advance(Outcome.SKIPPED)
            // Android's pin list can lag either a callback or a successful assistant Add click.
            // Resume must preserve both forms of acceptance, including a missing callback.
            // Only an explicit Retry may replace evidence already seen before this read. A new
            // callback must survive Retry even when the preceding click was already known.
            pending?.acceptanceObserved == true && (!retry || newAcceptance) ->
                resumed.copy(awaiting = pending.copy(requestedAtElapsed = now))
            else -> resumed.copy(awaiting = null)
        }
    }

    internal enum class Outcome { ADDED, EXISTING, SKIPPED }

    companion object {
        internal fun create(id: String, packages: List<String>, launcher: String, automatic: Boolean) =
            packages.filter { it.isNotBlank() }.distinct().let { entries ->
                BatchState(initialized = true, batchId = id, packages = entries,
                    status = if (entries.isEmpty()) BatchStatus.COMPLETED else BatchStatus.RUNNING,
                    automatic = automatic, launcherPackage = launcher)
            }
    }
}
