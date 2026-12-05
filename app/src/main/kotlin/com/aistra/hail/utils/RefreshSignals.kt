package com.aistra.hail.utils

import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.map

/** Package broadcasts share a quiet period; action completion and backend changes bypass it. */
internal class RefreshSignals(private val quietPeriodMillis: Long = 150L) {
    private val requests = MutableSharedFlow<Boolean>(extraBufferCapacity = 1,
        onBufferOverflow = BufferOverflow.DROP_OLDEST)

    @OptIn(FlowPreview::class)
    val changes = requests.debounce { coalesce -> if (coalesce) quietPeriodMillis else 0L }.map { Unit }

    fun request(coalesce: Boolean = false) {
        requests.tryEmit(coalesce)
    }
}
