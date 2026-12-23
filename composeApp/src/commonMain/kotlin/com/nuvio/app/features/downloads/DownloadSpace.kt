package com.nuvio.app.features.downloads

/** Kept free on any storage, so a download never fills it to the last byte. */
internal const val DOWNLOAD_SPACE_MARGIN_BYTES = 256L * 1024L * 1024L

/** Assumed for a video whose size nothing reports, when no other size is known. */
private const val ASSUMED_EPISODE_BYTES = 1536L * 1024L * 1024L

/** A size for every video: unknown ones are taken to be like the known ones. */
internal fun estimateDownloadSizes(sizes: List<Long?>): List<Long> {
    val known = sizes.filterNotNull().filter { it > 0L }
    val assumed = if (known.isEmpty()) ASSUMED_EPISODE_BYTES else known.sum() / known.size
    return sizes.map { size -> size?.takeIf { it > 0L } ?: assumed }
}

/** How many videos, taken in watching order, fit in [free] bytes. */
internal fun countThatFit(sizes: List<Long>, free: Long): Int {
    var used = 0L
    var count = 0
    for (size in sizes) {
        if (used + size > free) break
        used += size
        count++
    }
    return count
}

/** False when the storage does not say how much room it has, which is not the same as having none. */
internal val DownloadStorageVolume.sizeKnown: Boolean get() = totalBytes > 0L || freeBytes > 0L
