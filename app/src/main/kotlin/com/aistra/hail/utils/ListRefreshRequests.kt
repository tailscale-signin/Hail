package com.aistra.hail.utils

/** Main-thread request mailbox. Consuming a request never clears invalidations arriving during a load. */
internal class ListRefreshRequests {
    data class Request(val metadata: Boolean, val force: Boolean, val roles: Boolean,
                       val origins: Set<String>)

    private var pending: Request? = null
    val hasPending get() = pending != null

    fun request(metadata: Boolean, force: Boolean = false, roles: Boolean = false, origin: String) {
        merge(Request(metadata || force || roles, force, roles, setOf(origin)))
    }

    private fun merge(request: Request) {
        val previous = pending
        pending = Request(request.metadata || previous?.metadata == true,
            request.force || previous?.force == true, request.roles || previous?.roles == true,
            ((previous?.origins ?: emptySet()) + request.origins).take(8).toSet())
    }

    fun take(): Request? = pending.also { pending = null }

    /** A view can disappear while a shared metadata load continues for another consumer. */
    fun restore(request: Request) = merge(request)

    /** Presentation changes arriving during metadata loading can use the same resulting snapshot. */
    fun consumePresentation(): Boolean {
        val request = pending ?: return false
        if (request.metadata) return false
        pending = null
        return true
    }
}
