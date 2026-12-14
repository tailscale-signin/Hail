package com.aistra.hail.firewall.firewall

/** A focused-task observation confirms visibility only; it is not a frame or network test. */
object LaunchObservationEvidence {
    data class Fence(val generation: Long, val sequence: Long, val active: Boolean)
    data class Sample(val generation: Long = 0, val sequence: Long = 0,
        val key: String? = null, val observedAt: Long = -1, val active: Boolean = false)
    enum class Result { FOREGROUND_OBSERVED, NOT_OBSERVED, OBSERVER_UNAVAILABLE, OBSERVER_REPLACED }

    fun classify(key: String, fence: Fence, sample: Sample): Result = when {
        !fence.active -> Result.OBSERVER_UNAVAILABLE
        sample.generation != fence.generation -> Result.OBSERVER_REPLACED
        !sample.active -> Result.OBSERVER_UNAVAILABLE
        sample.sequence > fence.sequence && sample.key == key -> Result.FOREGROUND_OBSERVED
        else -> Result.NOT_OBSERVED
    }
}
