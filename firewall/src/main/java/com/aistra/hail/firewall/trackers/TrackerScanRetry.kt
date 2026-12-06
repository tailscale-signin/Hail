package com.aistra.hail.firewall.trackers

import kotlinx.coroutines.delay

/** Queue invalidation is not an unreadable-APK result and must not consume an explicit request. */
internal data class TrackerScanAttempt(
    val result: TrackerScanner.ScanResult,
    val superseded: Boolean = false,
)

/** An APK identity changed during parsing, even if its package broadcast has not arrived yet. */
internal class TrackerScanSupersededException : Exception()

internal object TrackerScanRetry {
    const val MAX_ATTEMPTS = 3

    suspend fun currentInstallation(
        pause: suspend (Long) -> Unit = { delay(it) },
        attempt: suspend () -> TrackerScanAttempt,
    ): TrackerScanner.ScanResult {
        repeat(MAX_ATTEMPTS) { index ->
            val outcome = attempt()
            // Preserve genuine failures and honest partial results. Only a superseded generation retries.
            if (!outcome.superseded) return outcome.result
            if (index + 1 < MAX_ATTEMPTS) pause(50L * (index + 1))
        }
        return TrackerScanner.ScanResult.Failed
    }
}
