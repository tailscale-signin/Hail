package com.aistra.hail.app

/** One short-lived explicit operation. Process death intentionally discards undo authority. */
internal class FreezeUndoState(private val lifetimeMs: Long = 120_000L) {
    data class Identity(val uid: Int, val installedAt: Long, val updatedAt: Long)
    data class Entry(val packageName: String, val actualMode: String, val identity: Identity, val policyRevision: String = "")
    data class Receipt(val revision: Long, val createdAt: Long, val backendEpoch: Long,
        val policyRevision: String, val entries: List<Entry>)
    private var revision = 0L
    private var receipt: Receipt? = null
    private data class InFlight(val receipt: Receipt, val remaining: Set<String>)
    private var inFlight: InFlight? = null

    @Synchronized fun newRequest(): Long { receipt = null; inFlight = null; return ++revision }
    @Synchronized fun currentRevision() = revision
    @Synchronized fun invalidate(packages: Set<String>? = null, identityChanged: Boolean = false) {
        val active = inFlight
        val activeTargets = if (identityChanged) active?.receipt?.entries?.map { it.packageName }?.toSet()
            else active?.remaining
        if (packages == null || receipt?.entries?.any { it.packageName in packages } == true ||
            activeTargets?.any { it in packages } == true) newRequest()
    }
    @Synchronized fun remember(request: Long, now: Long, epoch: Long, policy: String, entries: List<Entry>) {
        if (request != revision || entries.isEmpty() || entries.size > 2048) return
        receipt = Receipt(request, now, epoch, policy, entries.distinctBy { it.packageName }.toList())
    }
    @Synchronized fun peek(now: Long, epoch: Long): Receipt? {
        val value = receipt ?: return null
        if (value.revision != revision || value.backendEpoch != epoch || now < value.createdAt ||
            now - value.createdAt >= lifetimeMs) { receipt = null; return null }
        return value
    }
    @Synchronized fun take(now: Long, epoch: Long): Receipt? = peek(now, epoch)?.also {
        receipt = null
        inFlight = InFlight(it, it.entries.map { entry -> entry.packageName }.toSet())
    }

    /** Mark only the freshly checked batch immediately before dispatch. Its own CHANGED broadcasts
     * must not cancel untouched groups; installation replacement still invalidates the full receipt.
     */
    @Synchronized fun markSubmitted(value: Receipt, packages: Set<String>): Boolean {
        val active = inFlight ?: return false
        if (active.receipt != value || value.revision != revision ||
            packages.any { key -> value.entries.none { it.packageName == key } }) return false
        inFlight = active.copy(remaining = active.remaining - packages)
        return true
    }

    @Synchronized fun finish(value: Receipt) {
        if (inFlight?.receipt == value) inFlight = null
    }
    @Synchronized fun compatible(value: Receipt, now: Long, epoch: Long, policy: String): Boolean =
        value.revision == revision && value.backendEpoch == epoch && value.policyRevision == policy &&
            now >= value.createdAt && now - value.createdAt < lifetimeMs
}
