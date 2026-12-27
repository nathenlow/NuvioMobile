package com.nuvio.app.features.watchprogress

import com.nuvio.app.features.tracking.WatchProgressSource

internal fun projectWatchProgressSourceEntries(
    source: WatchProgressSource,
    nuvioEntries: Collection<WatchProgressEntry>,
    providerEntries: Collection<WatchProgressEntry>,
): List<WatchProgressEntry> = if (source.providerId == null) {
    nuvioEntries.toList()
} else {
    providerEntries.toList()
}

internal data class UnconfirmedProgressOverlay(
    val entries: List<WatchProgressEntry>,
    /** Keys the tracker has caught up with. */
    val confirmedKeys: Set<String>,
)

/**
 * Puts what was played on this device over the tracker's older answer, until the tracker knows of
 * it: a pause made offline, or one the tracker refused, would otherwise be lost for resuming.
 */
internal fun overlayUnconfirmedProgress(
    providerEntries: List<WatchProgressEntry>,
    unconfirmedEntries: Collection<WatchProgressEntry>,
    nowEpochMs: Long,
    contentId: (WatchProgressEntry) -> String = WatchProgressEntry::parentMetaId,
): UnconfirmedProgressOverlay {
    if (unconfirmedEntries.isEmpty()) return UnconfirmedProgressOverlay(providerEntries, emptySet())
    val newestByContent = mutableMapOf<String, Long>()
    providerEntries.forEach { entry ->
        val id = contentId(entry)
        newestByContent[id] = maxOf(newestByContent[id] ?: 0L, entry.lastUpdatedEpochMs)
    }
    val (confirmed, waiting) = unconfirmedEntries.partition { entry ->
        (newestByContent[contentId(entry)] ?: 0L) >= entry.lastUpdatedEpochMs ||
            nowEpochMs - entry.lastUpdatedEpochMs > UNCONFIRMED_PROGRESS_MAX_AGE_MS
    }
    fun identity(entry: WatchProgressEntry) = Triple(contentId(entry), entry.seasonNumber, entry.episodeNumber)
    val replaced = waiting.mapTo(hashSetOf(), ::identity)
    return UnconfirmedProgressOverlay(
        entries = providerEntries.filterNot { identity(it) in replaced } + waiting,
        confirmedKeys = confirmed.mapTo(hashSetOf()) { it.resolvedProgressKey() },
    )
}

private const val UNCONFIRMED_PROGRESS_MAX_AGE_MS = 30L * 24L * 60L * 60L * 1_000L
