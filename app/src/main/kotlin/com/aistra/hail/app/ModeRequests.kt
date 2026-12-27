package com.aistra.hail.app

/** Permission responses must belong to the current selection and the current view. */
internal class ModeRequests {
    private var revision = 0L
    private var island: Pair<Long, (Boolean) -> Unit>? = null

    fun next(): Long = ++revision
    fun current(ticket: Long) = ticket == revision

    // ActivityResultContracts.RequestPermission returns only a boolean, with no request ID.
    // Never replace its pending callback with a different target before the result arrives.
    fun beginIsland(ticket: Long, apply: (Boolean) -> Unit): Boolean {
        if (!current(ticket) || island != null) return false
        island = ticket to apply
        return true
    }

    fun finishIsland(granted: Boolean) {
        val (ticket, apply) = island ?: return
        island = null
        if (current(ticket)) apply(granted)
    }

    fun stop() {
        next()
        island = null
    }

    companion object {
        fun withScope(existing: Array<String>, requested: String): Array<String> =
            if (requested in existing) existing else existing + requested
    }
}
