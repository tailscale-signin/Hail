package com.aistra.hail.app

/** Keep newer events while retiring the work a completed read actually covered. */
internal class SnapshotInvalidations {
    data class Request(val generation: Long, val full: Boolean, val packages: Map<String, Boolean>)
    private data class Pending(val generation: Long, val metadataChanged: Boolean)

    private var generation = 0L
    private var fullGeneration: Long? = 0L
    private var rolesGeneration: Long? = null
    private val packages = linkedMapOf<String, Pending>()

    @Synchronized fun invalidate(changed: Collection<String>? = null, metadataChanged: Boolean = false) {
        generation++
        if (changed == null) fullGeneration = generation
        else changed.forEach { packages[it] = Pending(generation, metadataChanged || packages[it]?.metadataChanged == true) }
    }

    @Synchronized fun invalidateRoles() {
        generation++
        rolesGeneration = generation
    }

    @Synchronized fun request(forceFull: Boolean = false): Request? =
        if (fullGeneration == null && !forceFull && rolesGeneration == null && packages.isEmpty()) null
        // A bulk change is cheaper to read from one inventory than hundreds of direct Binder lookups.
        else Request(generation, fullGeneration != null || forceFull || packages.size >= 8,
            packages.mapValues { it.value.metadataChanged })

    /** The caller keeps this read as its baseline, then replays only events newer than the request. */
    @Synchronized fun commit(request: Request): Boolean {
        if (fullGeneration?.let { it <= request.generation } == true) fullGeneration = null
        if (rolesGeneration?.let { it <= request.generation } == true) rolesGeneration = null
        packages.entries.removeAll { it.value.generation <= request.generation }
        return fullGeneration == null && rolesGeneration == null && packages.isEmpty()
    }
}
