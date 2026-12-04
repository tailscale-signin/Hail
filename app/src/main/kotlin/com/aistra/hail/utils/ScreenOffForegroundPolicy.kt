package com.aistra.hail.utils

import kotlin.math.abs

/**
 * Resolves the foreground at one screen-off boundary, not the last-used app at worker execution.
 * Usage history is only processed in memory; it is not persisted in preferences or WorkManager.
 * A null result means evidence is insufficient or the lock cycle is no longer current.
 */
internal object ScreenOffForegroundPolicy {
    const val LOOKBACK_MS = 24 * 60 * 60 * 1000L
    const val MAX_AGE_MS = LOOKBACK_MS
    private const val SCREEN_EVENT_TOLERANCE_MS = 3_000L
    private const val LOCK_TRANSITION_MS = 1_000L
    private const val CLOCK_TOLERANCE_MS = 5_000L

    enum class Kind { RESUME, PAUSE, STOP, SCREEN_ON, SCREEN_OFF, LOCK_SHOWN, LOCK_HIDDEN, RESET }

    data class Event(
        val timestamp: Long,
        val kind: Kind,
        val packageName: String? = null,
        val activityName: String? = null
    )

    fun isCurrentClock(triggerWall: Long, triggerElapsed: Long, nowWall: Long, nowElapsed: Long): Boolean {
        if (triggerWall <= 0L || triggerElapsed < 0L) return false
        val wallAge = nowWall - triggerWall
        val elapsedAge = nowElapsed - triggerElapsed
        return wallAge in 0..MAX_AGE_MS && elapsedAge in 0..MAX_AGE_MS &&
            abs(wallAge - elapsedAge) <= CLOCK_TOLERANCE_MS
    }

    fun resolve(history: List<Event>, triggerWall: Long, requireScreenEvent: Boolean): Set<String>? {
        if (triggerWall <= 0L) return null
        // Kotlin's stable sort preserves the system's order for equal timestamps.
        val events = history.sortedBy { it.timestamp }
        val offIndex = if (requireScreenEvent) {
            val before = events.indexOfLast {
                it.kind == Kind.SCREEN_OFF && it.timestamp <= triggerWall &&
                    triggerWall - it.timestamp <= SCREEN_EVENT_TOLERANCE_MS
            }
            if (before >= 0) before else events.indexOfFirst {
                it.kind == Kind.SCREEN_OFF && it.timestamp > triggerWall &&
                    it.timestamp - triggerWall <= SCREEN_EVENT_TOLERANCE_MS
            }
        } else -1

        if (requireScreenEvent && offIndex < 0) return null
        val end = if (offIndex >= 0) offIndex else
            events.indexOfFirst { it.timestamp > triggerWall }.let { if (it < 0) events.size else it }
        val boundary = if (offIndex >= 0) events[offIndex].timestamp else triggerWall

        // A wake or new screen-off after this exact boundary makes the old job invalid.
        if (events.drop(if (offIndex >= 0) offIndex + 1 else end).any {
                it.kind == Kind.SCREEN_ON || it.kind == Kind.SCREEN_OFF || it.kind == Kind.RESET
            }) return null

        // Keyguard may pause the foreground just before SCREEN_NON_INTERACTIVE is recorded.
        // If it already switched activities in this short transition, evidence is ambiguous.
        val lockIndex = (0 until end).lastOrNull {
            events[it].kind == Kind.LOCK_SHOWN &&
                boundary - events[it].timestamp in 0..LOCK_TRANSITION_MS
        }
        val cutoff = if (lockIndex != null &&
            (lockIndex + 1 until end).none { events[it].kind == Kind.LOCK_HIDDEN }) {
            if ((lockIndex + 1 until end).any { events[it].kind == Kind.RESUME }) return null
            lockIndex
        } else end

        val active = linkedSetOf<Pair<String, String>>()
        val recentPauses = linkedMapOf<String, Long>()
        var keyguardShowing = false
        for (index in 0 until cutoff) {
            val event = events[index]
            when (event.kind) {
                Kind.RESET -> {
                    active.clear()
                    recentPauses.clear()
                    keyguardShowing = false
                }
                Kind.SCREEN_OFF -> {
                    active.clear()
                    recentPauses.clear()
                }
                Kind.LOCK_SHOWN -> {
                    active.clear()
                    recentPauses.clear()
                    keyguardShowing = true
                }
                Kind.LOCK_HIDDEN -> keyguardShowing = false
                Kind.SCREEN_ON -> recentPauses.clear()
                Kind.RESUME -> {
                    val pkg = event.packageName?.takeIf { it.isNotBlank() } ?: continue
                    // A later resumed activity supersedes earlier pauses, including Home.
                    recentPauses.clear()
                    active.add(pkg to event.activityName.orEmpty())
                }
                Kind.PAUSE, Kind.STOP -> {
                    val pkg = event.packageName?.takeIf { it.isNotBlank() } ?: continue
                    val removed = if (event.activityName.isNullOrEmpty()) {
                        active.removeAll { it.first == pkg }
                    } else active.remove(pkg to event.activityName)
                    if (removed && active.none { it.first == pkg }) recentPauses[pkg] = event.timestamp
                }
            }
        }

        val packages = active.mapTo(linkedSetOf()) { it.first }
        // A pause immediately preceding screen-off can be caused by Android turning off the screen.
        // Do not use old pauses or any package superseded by a later foreground transition.
        recentPauses.filterValues { boundary - it in 0..LOCK_TRANSITION_MS }.keys.let(packages::addAll)
        if (packages.isNotEmpty()) return packages
        // An already-shown keyguard with no foreground activity is a known empty foreground.
        // Otherwise do not guess from usage aggregates or stale activity history.
        return if (keyguardShowing) emptySet() else null
    }
}
