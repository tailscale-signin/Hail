package com.aistra.hail.app

/** Small synchronized journal: an event arriving during a read can never be cleared by that read. */
internal class SnapshotInvalidations {
    data class Request(val generation: Long, val full: Boolean, val packages: Map<String, Boolean>)

    private var generation = 0L
    private var full = true
    private var rolesDirty = false
    private val packages = linkedMapOf<String, Boolean>()

    @Synchronized fun invalidate(changed: Collection<String>? = null, metadataChanged: Boolean = false) {
        generation++
        if (changed == null) full = true
        else changed.forEach { packages[it] = metadataChanged || packages[it] == true }
    }

    @Synchronized fun invalidateRoles() {
        generation++
        rolesDirty = true
    }

    @Synchronized fun request(forceFull: Boolean = false): Request? =
        if (!full && !forceFull && !rolesDirty && packages.isEmpty()) null
        else Request(generation, full || forceFull, packages.toMap())

    @Synchronized fun commit(request: Request): Boolean {
        if (request.generation != generation) return false
        full = false
        rolesDirty = false
        packages.clear()
        return true
    }
}
