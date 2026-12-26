package com.nuvio.app.features.downloads

import kotlin.concurrent.Volatile

/**
 * Holds back download progress that comes in more often than once per [intervalMs]. Two reports that
 * race can at worst both count as due.
 */
internal class ProgressThrottle(private val intervalMs: Long) {
    @Volatile
    private var startedAtMs: Long? = null

    /** Whether the interval has passed at [nowMs]. A clock that went backwards counts as due. */
    fun isDue(nowMs: Long): Boolean {
        val started = startedAtMs ?: return true
        return nowMs < started || nowMs - started >= intervalMs
    }

    /** Starts the interval again at [nowMs]. */
    fun restart(nowMs: Long) {
        startedAtMs = nowMs
    }
}
