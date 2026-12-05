package com.aistra.hail.app

import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull

/** Wake launcher retries for the target package; missed broadcasts retain a bounded fallback. */
internal object LauncherChangeSignals {
    private val events = MutableSharedFlow<String>(
        extraBufferCapacity = 32, onBufferOverflow = BufferOverflow.DROP_OLDEST
    )

    fun changed(packageName: String) { events.tryEmit(packageName) }

    suspend fun await(packageName: String, timeoutMs: Long) {
        withTimeoutOrNull(timeoutMs) { events.first { it == packageName } }
    }
}
