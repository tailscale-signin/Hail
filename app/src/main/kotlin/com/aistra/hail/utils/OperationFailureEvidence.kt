package com.aistra.hail.utils

/** Bounded terminal evidence survives rotation without retaining exceptions or arbitrary objects. */
internal class OperationFailureEvidence(private val limit: Int = 8) {
    data class Failure(val packageName: String?, val category: String, val reason: String)
    private val failures = linkedSetOf<Failure>()
    private var omitted = 0

    @Synchronized fun record(packageName: String?, category: String, reason: String?) {
        val entry = Failure(packageName?.take(256), category.take(80), reason.orEmpty().take(240))
        if (entry in failures) return
        if (failures.size < limit) failures.add(entry) else omitted++
    }

    @Synchronized fun snapshot(): Pair<List<Failure>, Int> = failures.toList() to omitted
}
