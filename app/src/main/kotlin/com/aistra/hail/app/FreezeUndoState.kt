package com.aistra.hail.app

/** One short-lived explicit operation. Process death intentionally discards undo authority. */
internal class FreezeUndoState(private val lifetimeMs: Long = 120_000L) {
    data class Identity(val uid: Int, val installedAt: Long, val updatedAt: Long)
    data class Entry(val packageName: String, val actualMode: String, val identity: Identity, val policyRevision: String = "")
    data class Receipt(val revision: Long, val createdAt: Long, val backendEpoch: Long,
        val policyRevision: String, val entries: List<Entry>)
    private var revision = 0L
    private var receipt: Receipt? = null

    @Synchronized fun newRequest(): Long { receipt = null; return ++revision }
    @Synchronized fun currentRevision() = revision
    @Synchronized fun invalidate(packages: Set<String>? = null) {
        if (packages == null || receipt?.entries?.any { it.packageName in packages } == true) newRequest()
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
    @Synchronized fun take(now: Long, epoch: Long): Receipt? = peek(now, epoch)?.also { receipt = null }
    @Synchronized fun compatible(value: Receipt, now: Long, epoch: Long, policy: String): Boolean =
        value.revision == revision && value.backendEpoch == epoch && value.policyRevision == policy &&
            now >= value.createdAt && now - value.createdAt < lifetimeMs
}
