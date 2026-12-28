package com.nuvio.app.features.downloads

import com.nuvio.app.features.p2p.P2pDownloadStreamStats
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

internal data class DownloadPlatformRequest(
    val item: DownloadItem,
) {
    val sourceUrl: String get() = item.sourceUrl
    val sourceHeaders: Map<String, String> get() = item.sourceHeaders
    val destinationFileName: String get() = item.fileName
}

internal interface DownloadsTaskHandle {
    fun cancel()

    /**
     * Lets the transfer carry on without reporting here, for when its download is no longer listed.
     * True when the platform saves the outcome for the list to pick up, so this handle can be dropped.
     */
    fun detach(): Boolean = false
}

internal object DownloadTorrentStatsStore {
    private val _stats = MutableStateFlow<Map<String, P2pDownloadStreamStats>>(emptyMap())
    val stats: StateFlow<Map<String, P2pDownloadStreamStats>> = _stats.asStateFlow()

    fun update(downloadId: String, stats: P2pDownloadStreamStats) {
        _stats.update { it + (downloadId to stats) }
    }

    fun remove(downloadId: String) {
        _stats.update { it - downloadId }
    }

    private val _queued = MutableStateFlow<Set<String>>(emptySet())
    val queued: StateFlow<Set<String>> = _queued.asStateFlow()

    fun setQueued(downloadId: String, queued: Boolean) {
        _queued.update { if (queued) it + downloadId else it - downloadId }
    }
}

internal expect object DownloadsPlatformDownloader {
    fun start(
        request: DownloadPlatformRequest,
        onProgress: (downloadedBytes: Long, totalBytes: Long?) -> Unit,
        onSuccess: (localFileUri: String, totalBytes: Long?) -> Unit,
        onFailure: (message: String) -> Unit,
        onPaused: () -> Unit,
    ): DownloadsTaskHandle

    fun restoreItem(item: DownloadItem): DownloadItem

    fun removeFile(localFileUri: String?): Boolean

    fun removePartialFile(destinationFileName: String): Boolean

    fun resolveLocalFileUri(localFileUri: String?, destinationFileName: String): String?

    fun openDownloadsDirectory(): Boolean

    /**
     * True when the platform keeps the waiting line and the concurrent limit itself, so queued
     * downloads still start while the app is closed. Then every download is handed over at once.
     */
    val managesQueue: Boolean

    /** Whether a download can be written straight to a drive; otherwise it is moved there when done. */
    val writesToDrive: Boolean

    /** Whether the platform is holding this download back for a free slot. */
    fun isQueued(fileName: String): Boolean

    /** Tells the platform the order downloads should start in, and to start any that now fit. */
    fun reprioritize(fileNames: List<String>)

    /** Places downloads can be stored. A single entry means there is nothing to choose. */
    fun storageVolumes(): List<DownloadStorageVolume>

    /** The volume new downloads go to. Falls back to the app's own storage when the chosen one is not connected. */
    fun selectedStorageVolumeId(): String

    fun selectStorageVolume(volumeId: String)

    /** The volume holding this download's files, or null when none are found. */
    fun storageVolumeIdOf(item: DownloadItem): String?

    /** The storage an unfinished download is written to, also before it has a file and while that is not connected. */
    fun boundStorageIdOf(item: DownloadItem): String

    /** False when an unfinished download cannot go on until its card or drive is back. */
    fun isStorageConnected(item: DownloadItem): Boolean

    /** True when the file is on removable storage that is not connected right now. */
    fun isOnDisconnectedStorage(localFileUri: String?): Boolean

    /**
     * Moves a download's files (video or partial file, subtitles and pictures) to [volumeId] and returns the
     * item with its new file location. [onBytes] reports bytes handled. Throws if it cannot finish, leaving
     * the files where they were.
     */
    suspend fun moveToVolume(item: DownloadItem, volumeId: String, onBytes: (Long) -> Unit): DownloadItem

    /** A move between storages began: keep it going with the app out of sight and show its progress. */
    fun onStorageMoveStarted()

    /** A move ended; [message] says how, for a notification. */
    fun onStorageMoveFinished(message: String)

    /** Names of everything in the downloads folder: videos, partial files and their side folders. */
    fun listDownloadEntries(): List<String>

    /** Files of unfinished downloads the platform keeps track of itself, whichever profile they belong to. */
    fun fileNamesInTransfer(): Set<String>
}
