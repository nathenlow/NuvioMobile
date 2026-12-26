package com.nuvio.app.features.downloads

import kotlin.concurrent.Volatile

internal const val PROGRESS_SAVE_INTERVAL_MS = 10_000L

/**
 * Decides when download progress is worth saving: at most once per [intervalMs] across all downloads.
 * Two reports that race can at worst save twice.
 */
internal class ProgressSaveThrottle(private val intervalMs: Long = PROGRESS_SAVE_INTERVAL_MS) {
    @Volatile
    private var lastSavedAtMs: Long? = null

    /** Whether progress should be saved at [nowMs]. A clock that went backwards counts as due. */
    fun isDue(nowMs: Long): Boolean {
        val last = lastSavedAtMs ?: return true
        return nowMs < last || nowMs - last >= intervalMs
    }

    /** Any save, of progress or not, starts the interval again. */
    fun onSaved(nowMs: Long) {
        lastSavedAtMs = nowMs
    }
}
