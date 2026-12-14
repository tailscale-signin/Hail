package com.aistra.hail.ui.home

/** Presentation estimate only. AppManager always resolves identity and permissions again. */
internal object BulkFreezePreview {
    enum class State { READY, ALREADY_FROZEN, ABSENT }
    data class Target(val packageName: String, val state: State, val uid: Int?, val excluded: Boolean)
    data class Summary(val ready: Int, val settled: Int, val absent: Int, val excluded: Int, val sharedUid: Int)

    fun summarize(targets: Collection<Target>, installedUidCounts: Map<Int, Int>): Summary {
        val unique = targets.distinctBy { it.packageName }
        return Summary(
            ready = unique.count { !it.excluded && it.state == State.READY },
            settled = unique.count { !it.excluded && it.state == State.ALREADY_FROZEN },
            absent = unique.count { !it.excluded && it.state == State.ABSENT },
            excluded = unique.count { it.excluded },
            sharedUid = unique.count { it.state != State.ABSENT && it.uid != null && (installedUidCounts[it.uid] ?: 0) > 1 },
        )
    }
}
