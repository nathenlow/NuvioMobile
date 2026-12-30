package com.nuvio.app.features.downloads

import com.nuvio.app.features.details.MetaDetailsRepository
import com.nuvio.app.features.p2p.P2pSettingsRepository
import com.nuvio.app.features.p2p.buildP2pMagnetUri
import com.nuvio.app.features.player.SubtitleRequestExtras
import com.nuvio.app.features.player.addonSubtitleRequests
import com.nuvio.app.features.profiles.MAX_PROFILES
import com.nuvio.app.features.profiles.ProfileRepository
import com.nuvio.app.features.streams.StreamItem
import kotlinx.atomicfu.locks.SynchronizedObject
import kotlinx.atomicfu.locks.synchronized
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import com.nuvio.app.core.ui.NuvioToastController
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.update
import kotlinx.serialization.Serializable
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import nuvio.composeapp.generated.resources.*
import org.jetbrains.compose.resources.getString

object DownloadsRepository {
    /**
     * Held while the list, the queue or the handles change. The app's screens, the platform's callbacks
     * and moves between storages all do that, each on their own thread.
     */
    private val stateLock = SynchronizedObject()

    private inline fun <T> locked(block: () -> T): T = synchronized(stateLock, block)

    private val _uiState = MutableStateFlow(DownloadsUiState())
    val uiState: StateFlow<DownloadsUiState> = _uiState.asStateFlow()

    private val _hasUnseenCompleted = MutableStateFlow(false)
    val hasUnseenCompleted: StateFlow<Boolean> = _hasUnseenCompleted.asStateFlow()

    private val activeHandles = mutableMapOf<String, DownloadsTaskHandle>()

    /** Downloads waiting for a free slot, in the order they were queued. */
    private val startQueue = ArrayDeque<String>()

    /** Every episode's details per show, kept while the show has downloads. Dropped when it has none. */
    private var episodeSnapshots: Map<String, List<SavedEpisode>> = emptyMap()

    private val _saveFullEpisodeList = MutableStateFlow(true)
    val saveFullEpisodeList: StateFlow<Boolean> = _saveFullEpisodeList.asStateFlow()

    private val _maxConcurrentDownloads = MutableStateFlow(DEFAULT_MAX_CONCURRENT_DOWNLOADS)
    val maxConcurrentDownloads: StateFlow<Int> = _maxConcurrentDownloads.asStateFlow()
    private val _preferredResolution = MutableStateFlow(0)
    /** The resolution bulk downloads prefer among cached streams; 0 follows the addon ranking only. */
    val preferredResolution: StateFlow<Int> = _preferredResolution.asStateFlow()
    private var hasLoaded = false
    /** The profile the list belongs to. The active one changes a moment earlier when profiles are switched. */
    private var loadedProfileId = 1
    private val listProfileId: Int get() = if (hasLoaded) loadedProfileId else ProfileRepository.activeProfileId
    /** What the connected drives hold, including titles hidden because the device has its own copy. */
    private var driveItems: List<DownloadItem> = emptyList()
    private var driveJob: Job? = null
    private var nextDownloadOrdinal = 0L

    fun ensureLoaded(): Unit = locked {
        if (!hasLoaded) loadFromDisk()
    }

    private fun observeDrive() {
        if (driveJob != null || !DownloadsDrive.supported) return
        DownloadsDrive.refresh()
        // Off the main thread: it looks at the storages, which can be slow right after one was plugged in.
        driveJob = CoroutineScope(SupervisorJob() + Dispatchers.Default).launch {
            DownloadsDrive.state.collect(::onDriveChanged)
        }
    }

    /** A drive came or went: its titles join or leave the list, and downloads waiting for it start. */
    private fun onDriveChanged(state: DriveState): Unit = locked {
        if (!hasLoaded) return
        // One whose deletion is still under way is on the drive, but no longer in the list.
        driveItems = state.items.filterNot { it.localFileUri in pendingDeletes }
        val local = _uiState.value.items.filterNot { it.isOnDriveLibrary }
        val merged = mergeDriveLibrary(local, driveItems)
        if (merged != _uiState.value.items) {
            _uiState.value = _uiState.value.copy(items = merged)
        }
        removeCopiesReplacedOnDrive()
        val connected = state.drives.mapTo(hashSetOf()) { it.id }
        failedMoves.values.retainAll(connected)
        reportedMoves.values.retainAll(connected)
        if (pendingDeletes.values.any { !DownloadsPlatformDownloader.isOnDisconnectedStorage(it.uri) }) startDeleting()
        resumeWaitingForStorage()
        resumeWaitingForSpace()
        movePendingToDrive()
    }

    /** For those that finished straight to a drive while the list was not loaded, once the drive lists them. */
    private fun removeCopiesReplacedOnDrive() {
        val (listed, unread) = finishedOnDrive.partition { finished -> driveItems.any { it.id == finished.id } }
        finishedOnDrive = unread
        listed.forEach(::removeReplacedCopies)
    }

    /** Starts downloads whose card or drive is back. */
    internal fun resumeWaitingForStorage(): Unit = locked {
        _uiState.value.items
            .filter { it.waitingForDrive && it.status == DownloadStatus.Paused && !needsMissingStorage(it) }
            .forEach { resumeDownload(it.id) }
    }

    /** True for a download that stopped because its card or drive is gone, as long as that is not back. */
    fun needsMissingStorage(item: DownloadItem): Boolean =
        item.waitingForDrive && item.status == DownloadStatus.Paused && !DownloadsPlatformDownloader.isStorageConnected(item)

    /**
     * Sends downloads that wait for a missing card or drive to [volumeId] instead. They start from the
     * beginning, as what they had so far is on the storage that is gone.
     */
    fun changeStorageOfWaiting(downloadIds: Set<String>, volumeId: String): Unit = locked {
        val driveId = volumeId.takeIf(::isDriveVolumeId)
        _uiState.value.items.filter { it.id in downloadIds && needsMissingStorage(it) }.forEach { item ->
            replaceItem(
                item.copy(
                    chosenStorageId = volumeId,
                    driveId = driveId.takeIf { DownloadsPlatformDownloader.writesToDrive },
                    moveToDriveId = driveId.takeUnless { DownloadsPlatformDownloader.writesToDrive },
                    downloadedBytes = 0L,
                ),
            )
            resumeDownload(item.id)
        }
    }

    private var pendingMoveJob: Job? = null

    /** Held by whatever moves files, as two moves of the same video would undo each other. */
    private val moveLock = Mutex()

    /** Downloads whose move to a drive failed, by that drive: not tried again until it is plugged in anew. */
    private val failedMoves = mutableMapOf<String, String>()

    /** Downloads the user was told about, as they could not be moved to the drive that is connected. */
    private val reportedMoves = mutableMapOf<String, String>()

    /** Finished straight to a drive while the app was closed; the copies they replaced are still to be deleted. */
    private var finishedOnDrive: List<DownloadItem> = emptyList()

    /** Moves finished downloads that were meant for a drive there, for those whose drive is connected. */
    fun movePendingToDrive() {
        if (DownloadsPlatformDownloader.writesToDrive) return
        if (pendingMoveJob?.isActive == true || storageJob?.isActive == true) return
        pendingMoveJob = storageScope.launch {
            val tried = hashSetOf<String>()
            // One at a time with the moves the user starts, which get their turn between two videos.
            while (moveLock.withLock { moveNextPending(tried) }) Unit
        }
    }

    /** Moves one download that was meant for a connected drive. False when there is none left to try. */
    private suspend fun moveNextPending(tried: MutableSet<String>): Boolean {
        awaitDeletes()
        DownloadsDrive.updateSpace()
        val drives = DownloadsDrive.state.value.drives.associateBy { it.id }
        val (item, owner) = locked {
            _uiState.value.items.firstOrNull {
                it.status == DownloadStatus.Completed && it.moveToDriveId in drives &&
                    it.id !in tried && it.id !in failedMoves
            } to loadedProfileId
        }
        if (item == null) return false
        tried += item.id
        val drive = drives.getValue(item.moveToDriveId.orEmpty())
        if (drive.sizeKnown && drive.freeBytes < item.sizeOnDiskBytes + STORAGE_SAFETY_MARGIN_BYTES) {
            reportStuckMove(item, drive)
            return true
        }
        val moved = try {
            DownloadsPlatformDownloader.moveToVolume(item, drive.id) {}
        } catch (error: CancellationException) {
            throw error
        } catch (error: Throwable) {
            // It stays on the device. The failed copy changed the drive, so that is no reason to try again.
            // When the drive was pulled, the next connection is.
            locked {
                if (DownloadsDrive.state.value.drives.any { it.id == drive.id }) failedMoves[item.id] = drive.id
            }
            reportStuckMove(item, drive)
            return true
        }
        if (moved.driveId == null) return true
        // Only now is it next to the copy on the drive that it was downloaded to replace.
        if (finishMove(owner, item, moved)) locked { if (owner == listProfileId) removeReplacedCopies(moved) }
        return true
    }

    /** Says once per connection of [drive] that [item] could not be moved to it. */
    private suspend fun reportStuckMove(item: DownloadItem, drive: DownloadStorageVolume) {
        if (locked { reportedMoves.put(item.id, drive.id) } != null) return
        NuvioToastController.show(getString(Res.string.downloads_move_to_drive_failed, item.title, drive.label))
    }

    /** Starts downloads that stopped for lack of room, as far as there is room for them now. */
    private fun resumeWaitingForSpace(): Unit = locked {
        val waiting = _uiState.value.items.filter { it.waitingForSpace && it.status == DownloadStatus.Paused }
        if (waiting.isEmpty()) return
        val volumes = DownloadsPlatformDownloader.storageVolumes()
        val budget = volumes.associate {
            it.id to if (it.sizeKnown) it.freeBytes - DOWNLOAD_SPACE_MARGIN_BYTES else Long.MAX_VALUE
        }.toMutableMap()
        waiting.forEach { item ->
            val volumeId = storageBoundFor(item)
            val room = budget[volumeId] ?: return@forEach
            val needed = item.totalBytes?.let { (it - item.downloadedBytes).coerceAtLeast(0L) } ?: 1L
            if (needed > room) return@forEach
            budget[volumeId] = room - needed
            resumeDownload(item.id)
        }
    }

    fun onProfileChanged(): Unit = locked {
        // The other profile's downloads carry on, and their outcome waits until that profile is back.
        activeHandles.entries.removeAll { it.value.detach() }
        loadFromDisk()
    }

    fun setMaxConcurrentDownloads(value: Int): Unit = locked {
        val limit = value.coerceIn(MIN_CONCURRENT_DOWNLOADS, MAX_CONCURRENT_DOWNLOADS)
        _maxConcurrentDownloads.value = limit
        DownloadsStorage.saveMaxConcurrentDownloads(limit)
        pumpQueue()
        syncPlatformPriority()
    }

    fun markCompletedSeen() {
        _hasUnseenCompleted.value = false
    }

    fun clearLocalState(): Unit = locked {
        activeHandles.values.forEach(DownloadsTaskHandle::cancel)
        activeHandles.clear()
        startQueue.clear()
        failedMoves.clear()
        reportedMoves.clear()
        finishedOnDrive = emptyList()
        hasLoaded = false
        _hasUnseenCompleted.value = false
        _uiState.value = DownloadsUiState()
        notifyLiveStatusPlatform()
    }

    fun findPlayableDownloadByVideoId(videoId: String?): DownloadItem? {
        ensureLoaded()
        val normalizedVideoId = videoId?.trim().orEmpty()
        if (normalizedVideoId.isBlank()) return null
        return _uiState.value.items.firstOrNull { item ->
            item.videoId == normalizedVideoId && item.hasPlayableLocalFile()
        }
    }

    fun findPlayableDownload(
        parentMetaId: String,
        seasonNumber: Int? = null,
        episodeNumber: Int? = null,
        videoId: String? = null,
    ): DownloadItem? {
        ensureLoaded()
        val items = _uiState.value.items
        val normalizedParentMetaId = parentMetaId.trim()

        findPlayableDownloadByVideoId(videoId)?.let { return it }

        return if (seasonNumber != null && episodeNumber != null) {
            items.firstOrNull { item ->
                item.parentMetaId == normalizedParentMetaId &&
                    item.seasonNumber == seasonNumber &&
                    item.episodeNumber == episodeNumber &&
                    item.hasPlayableLocalFile()
            }
        } else {
            items.firstOrNull { item ->
                item.parentMetaId == normalizedParentMetaId &&
                    item.seasonNumber == null &&
                    item.episodeNumber == null &&
                    item.hasPlayableLocalFile()
            }
        }
    }

    fun playableLocalFileUri(item: DownloadItem): String? {
        ensureLoaded()
        if (item.status != DownloadStatus.Completed) return null
        val resolvedUri = DownloadsPlatformDownloader.resolveLocalFileUri(
            localFileUri = item.localFileUri,
            destinationFileName = item.fileName,
        ) ?: return null

        if (resolvedUri != item.localFileUri) {
            mutateItem(item.id) { current ->
                if (current.fileName == item.fileName) {
                    current.copy(
                        localFileUri = resolvedUri,
                        updatedAtEpochMs = DownloadsClock.nowEpochMs(),
                    )
                } else {
                    current
                }
            }
        }

        return resolvedUri
    }

    /** Restarts a download, usually a failed one, with another stream of the same episode. */
    fun switchStream(item: DownloadItem, stream: StreamItem): DownloadEnqueueResult =
        enqueueFromStream(
            contentType = item.contentType,
            videoId = item.videoId,
            parentMetaId = item.parentMetaId,
            parentMetaType = item.parentMetaType,
            title = item.title,
            logo = item.logo,
            poster = item.poster,
            background = item.background,
            seasonNumber = item.seasonNumber,
            episodeNumber = item.episodeNumber,
            episodeTitle = item.episodeTitle,
            episodeThumbnail = item.episodeThumbnail,
            stream = stream,
            // One that waits for its storage goes on waiting for it.
            targetVolumeId = item.chosenStorageId ?: storageBoundFor(item).takeIf { needsMissingStorage(item) },
        )

    fun enqueueFromStream(
        contentType: String,
        videoId: String,
        parentMetaId: String,
        parentMetaType: String,
        title: String,
        logo: String?,
        poster: String?,
        background: String?,
        seasonNumber: Int?,
        episodeNumber: Int?,
        episodeTitle: String?,
        episodeThumbnail: String?,
        stream: StreamItem,
        /** The storage to save to, when the user chose one for this download. */
        targetVolumeId: String? = null,
    ): DownloadEnqueueResult = locked {
        ensureLoaded()

        val directUrl = stream.playableDirectUrl
            ?.trim()
            ?.takeIf { it.isNotBlank() }
        val torrentSource = if (directUrl == null) {
            val infoHash = stream.p2pInfoHash ?: return DownloadEnqueueResult.MissingUrl
            if (!P2pSettingsRepository.isVisible) {
                return DownloadEnqueueResult.UnsupportedFormat
            }
            P2pSettingsRepository.ensureLoaded()
            if (!P2pSettingsRepository.uiState.value.p2pEnabled) {
                return DownloadEnqueueResult.P2pDisabled
            }
            DownloadTorrentSource(
                infoHash = infoHash,
                fileIdx = stream.p2pFileIdx,
                filename = stream.behaviorHints.filename,
                trackers = stream.p2pTrackers,
            )
        } else {
            null
        }
        val sourceUrl = directUrl
            ?: torrentSource?.let { buildP2pMagnetUri(it.infoHash, it.trackers) }
            ?: return DownloadEnqueueResult.MissingUrl

        // A ClearKey file would be stored encrypted, with no keys to play it back.
        if ((torrentSource == null && !sourceUrl.isSupportedDownloadUrl()) || stream.behaviorHints.clearKeys != null) {
            return DownloadEnqueueResult.UnsupportedFormat
        }

        val now = DownloadsClock.nowEpochMs()
        val logicalKey = buildLogicalKey(
            parentMetaId = parentMetaId,
            seasonNumber = seasonNumber,
            episodeNumber = episodeNumber,
        )

        var replacedExisting = false
        val currentItems = _uiState.value.items.toMutableList()
        val settingId = DownloadsPlatformDownloader.selectedStorageVolumeId()
        val driveId = (targetVolumeId ?: settingId).takeIf(::isDriveVolumeId)
        // The setting's card is already out: the app offered the storage that stands in for it, so that one is kept.
        val standInId = settingId.takeIf { id -> DownloadsStorage.loadStorageVolumeId()?.let { it != id } == true }
        // A copy on a drive is only replaced by a download to that same drive.
        for (existing in currentItems.toList()) {
            if (existing.logicalContentKey != logicalKey || (existing.isOnDriveLibrary && existing.driveId != driveId)) continue
            replacedExisting = true
            // A copy that can be watched stays until the new one has finished (see removeReplacedCopies).
            if (existing.hasPlayableLocalFile()) continue
            activeHandles.remove(existing.id)?.cancel()
            startQueue.remove(existing.id)
            deleteFilesLater(listOf(existing))
            DownloadsPlatformDownloader.removePartialFile(existing.fileName)
            currentItems.removeAll { it.id == existing.id }
        }

        // Save what the offline library needs to show this title without the network.
        val meta = MetaDetailsRepository.peek(parentMetaType, parentMetaId)
        val episodeVideo = meta?.videos?.firstOrNull { video ->
            video.season == seasonNumber && video.episode == episodeNumber
        }

        val downloadId = nextDownloadId(now)
        val fileName = buildFileName(
            title = title,
            seasonNumber = seasonNumber,
            episodeNumber = episodeNumber,
            episodeTitle = episodeTitle,
            fallbackTitle = stream.streamLabel,
            sourceUrl = sourceUrl,
            sourceFileName = stream.behaviorHints.filename,
            downloadId = downloadId,
        )

        val item = DownloadItem(
            id = downloadId,
            contentType = contentType,
            parentMetaId = parentMetaId,
            parentMetaType = parentMetaType,
            videoId = videoId,
            title = title,
            logo = logo,
            poster = poster,
            background = background,
            seasonNumber = seasonNumber,
            episodeNumber = episodeNumber,
            episodeTitle = episodeTitle,
            episodeThumbnail = episodeThumbnail,
            streamTitle = stream.streamLabel,
            streamSubtitle = stream.streamSubtitle,
            providerName = stream.addonName,
            providerAddonId = stream.addonId,
            sourceUrl = sourceUrl,
            sourceHeaders = sanitizeRequestHeaders(stream.behaviorHints.proxyHeaders?.request),
            sourceResponseHeaders = sanitizeResponseHeaders(stream.behaviorHints.proxyHeaders?.response),
            torrentSource = torrentSource,
            subtitleRequests = addonSubtitleRequests(
                type = contentType,
                videoId = videoId,
                extras = SubtitleRequestExtras.from(stream.behaviorHints, sourceUrl),
            ),
            sourceSubtitles = stream.externalSubtitles,
            localFileUri = null,
            fileName = fileName,
            status = DownloadStatus.Downloading,
            downloadedBytes = 0L,
            totalBytes = null,
            errorMessage = null,
            createdAtEpochMs = now,
            updatedAtEpochMs = now,
            description = meta?.description?.takeIf { it.isNotBlank() },
            releaseInfo = meta?.releaseInfo?.takeIf { it.isNotBlank() },
            genres = meta?.genres.orEmpty(),
            imdbRating = meta?.imdbRating?.takeIf { it.isNotBlank() },
            runtime = meta?.runtime?.takeIf { it.isNotBlank() },
            episodeOverview = episodeVideo?.overview?.takeIf { it.isNotBlank() },
            driveId = driveId.takeIf { DownloadsPlatformDownloader.writesToDrive },
            moveToDriveId = driveId.takeUnless { DownloadsPlatformDownloader.writesToDrive },
            chosenStorageId = targetVolumeId ?: standInId,
        )

        // New downloads join the end of the active ones, so a batch keeps the order it was queued in.
        val lastActiveIndex = currentItems.indexOfLast { it.status != DownloadStatus.Completed }
        currentItems.add(lastActiveIndex + 1, item)
        publish(currentItems)
        meta?.let(::captureEpisodeSnapshot)
        persist()
        startDownload(item)

        return if (replacedExisting) {
            DownloadEnqueueResult.Replaced
        } else {
            DownloadEnqueueResult.Started
        }
    }

    fun pauseDownload(downloadId: String): Unit = locked {
        ensureLoaded()
        val item = _uiState.value.items.firstOrNull { it.id == downloadId } ?: return
        if (item.status != DownloadStatus.Downloading) return

        activeHandles.remove(downloadId)?.cancel()
        startQueue.remove(downloadId)
        mutateItem(downloadId) { current ->
            current.copy(
                status = DownloadStatus.Paused,
                updatedAtEpochMs = DownloadsClock.nowEpochMs(),
                errorMessage = null,
            )
        }
        pumpQueue()
    }

    fun pauseActiveDownloads(): Unit = locked {
        ensureLoaded()
        _uiState.value.items
            .filter { it.status == DownloadStatus.Downloading }
            .map { it.id }
            .forEach(::pauseDownload)
    }

    fun resumePausedDownloads(): Unit = locked {
        ensureLoaded()
        _uiState.value.items
            .filter { it.status == DownloadStatus.Paused && !needsMissingStorage(it) }
            .map { it.id }
            .forEach(::resumeDownload)
    }

    fun resumeDownload(downloadId: String): Unit = locked {
        ensureLoaded()
        val item = _uiState.value.items.firstOrNull { it.id == downloadId } ?: return
        if (item.status != DownloadStatus.Paused && item.status != DownloadStatus.Failed) return

        val reset = item.copy(
            status = DownloadStatus.Downloading,
            errorMessage = null,
            localFileUri = null,
            waitingForDrive = false,
            waitingForSpace = false,
            updatedAtEpochMs = DownloadsClock.nowEpochMs(),
        )

        replaceItem(reset)
        persist()
        startDownload(reset)
    }

    fun retryDownload(downloadId: String) {
        resumeDownload(downloadId)
    }

    internal fun reattachBackgroundDownload(downloadId: String): Unit = locked {
        if (!hasLoaded) return
        val item = _uiState.value.items.firstOrNull { it.id == downloadId } ?: return
        activeHandles.remove(downloadId)?.cancel()
        val restored = DownloadsPlatformDownloader.restoreItem(item)
        replaceItem(restored)
        persist()
        if (restored.status == DownloadStatus.Downloading) startDownload(restored)
    }

    fun cancelDownload(downloadId: String): Unit = locked {
        ensureLoaded()
        removeDownloads(_uiState.value.items.filter { it.id == downloadId })
    }

    /**
     * Cancels every download that is not finished, deleting its partial file. Finished downloads are
     * kept. With [parentMetaId] only that show's downloads are cancelled. Returns how many were cancelled.
     */
    fun cancelUnfinishedDownloads(parentMetaId: String? = null): Int = locked {
        ensureLoaded()
        val showId = parentMetaId?.trim()
        val targets = _uiState.value.items.filter { item ->
            item.status != DownloadStatus.Completed && (showId == null || item.parentMetaId.trim() == showId)
        }
        return removeDownloads(targets)
    }

    /**
     * Resumes every paused or failed download, first episode first. With [parentMetaId] only that
     * show's downloads are resumed. Returns how many were resumed.
     */
    fun resumeAllDownloads(parentMetaId: String? = null): Int = locked {
        ensureLoaded()
        val showId = parentMetaId?.trim()
        val targets = _uiState.value.items
            .filter { item ->
                (item.status == DownloadStatus.Paused || item.status == DownloadStatus.Failed) &&
                    !needsMissingStorage(item) && (showId == null || item.parentMetaId.trim() == showId)
            }
            .sortedForSeriesDownloads()
        targets.forEach { resumeDownload(it.id) }
        return targets.size
    }

    /**
     * Refreshes the details saved with a title's downloads from freshly loaded [meta], so the offline
     * pages stay current. Only titles that already have downloads are touched: nothing is saved for
     * a title without any, and the details still go when its last download does.
     */
    fun refreshSavedMetadata(meta: com.nuvio.app.features.details.MetaDetails): Unit = locked {
        ensureLoaded()
        val showId = meta.id.trim()
        if (_uiState.value.items.none { it.parentMetaId.trim() == showId }) return
        val snapshotsBefore = episodeSnapshots
        captureEpisodeSnapshot(meta)
        var changed = snapshotsBefore != episodeSnapshots
        val updated = _uiState.value.items.map { item ->
            if (item.parentMetaId.trim() != showId) return@map item
            val video = meta.videos.firstOrNull { it.season == item.seasonNumber && it.episode == item.episodeNumber }
                .takeIf { item.isEpisode }
            val refreshed = item.copy(
                title = meta.name.takeIf { it.isNotBlank() } ?: item.title,
                poster = meta.poster?.takeIf { it.isNotBlank() } ?: item.poster,
                background = meta.background?.takeIf { it.isNotBlank() } ?: item.background,
                logo = meta.logo?.takeIf { it.isNotBlank() } ?: item.logo,
                description = meta.description?.takeIf { it.isNotBlank() } ?: item.description,
                releaseInfo = meta.releaseInfo?.takeIf { it.isNotBlank() } ?: item.releaseInfo,
                genres = meta.genres.ifEmpty { item.genres },
                imdbRating = meta.imdbRating?.takeIf { it.isNotBlank() } ?: item.imdbRating,
                runtime = meta.runtime?.takeIf { it.isNotBlank() } ?: item.runtime,
                episodeTitle = video?.title?.takeIf { it.isNotBlank() } ?: item.episodeTitle,
                episodeThumbnail = video?.thumbnail?.takeIf { it.isNotBlank() } ?: item.episodeThumbnail,
                episodeOverview = video?.overview?.takeIf { it.isNotBlank() } ?: item.episodeOverview,
            )
            if (refreshed != item) changed = true
            refreshed
        }
        if (changed) {
            publish(updated)
            persist()
        }
        backfillArtwork()
    }

    private val artworkScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var artworkJob: Job? = null

    /**
     * Saves the pictures of finished downloads that are not on the device yet, for downloads made
     * before pictures were kept. Needs the network; failures are ignored and tried again next time.
     */
    fun backfillArtwork() {
        ensureLoaded()
        if (artworkJob?.isActive == true) return
        val targets = _uiState.value.items.filter { it.status == DownloadStatus.Completed }
        if (targets.isEmpty()) return
        artworkJob = artworkScope.launch {
            var saved = false
            for (item in targets) {
                val uri = DownloadsPlatformDownloader.resolveLocalFileUri(item.localFileUri, item.fileName) ?: continue
                val before = ArtworkKind.entries.count { DownloadArtwork.localUri(uri, it) != null }
                DownloadArtwork.prepare(item, uri)
                val after = ArtworkKind.entries.count { DownloadArtwork.localUri(uri, it) != null }
                if (after > before) saved = true
            }
            if (saved) onArtworkSaved()
        }
    }

    /** Makes the screens that show saved pictures read them again. */
    internal fun onArtworkSaved() {
        locked { _uiState.value = _uiState.value.copy(artworkRevision = _uiState.value.artworkRevision + 1) }
    }

    private val storageScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var storageJob: Job? = null

    private val _storageMigration = MutableStateFlow(StorageMigrationState())
    val storageMigration: StateFlow<StorageMigrationState> = _storageMigration.asStateFlow()

    fun storageVolumes(): List<DownloadStorageVolume> = DownloadsPlatformDownloader.storageVolumes()

    fun selectedStorageVolumeId(): String = DownloadsPlatformDownloader.selectedStorageVolumeId()

    /** New downloads are saved to [volumeId]. Existing ones stay where they are until moved. */
    fun selectStorageVolume(volumeId: String) {
        DownloadsPlatformDownloader.selectStorageVolume(volumeId)
        // Those that had not started follow the setting, so they may no longer wait for a missing storage.
        resumeWaitingForStorage()
    }

    /** The storage an unfinished download is written to, also before it has a file and while that is not connected. */
    internal fun storageBoundFor(item: DownloadItem): String = DownloadsPlatformDownloader.boundStorageIdOf(item)

    fun storageVolumeIdOf(item: DownloadItem): String? = DownloadsPlatformDownloader.storageVolumeIdOf(item)

    /** Downloads whose files are not on [volumeId]. */
    fun downloadsOutsideStorage(volumeId: String): List<DownloadItem> {
        ensureLoaded()
        return downloadsOutsideStorage(_uiState.value.items, volumeId)
    }

    private fun downloadsOutsideStorage(items: List<DownloadItem>, volumeId: String): List<DownloadItem> =
        items.filter { item ->
            // Drive titles stay on their drive; only finished device downloads can be moved to one.
            if (item.isOnDriveLibrary) return@filter false
            if (isDriveVolumeId(volumeId) && item.status != DownloadStatus.Completed) return@filter false
            val where = DownloadsPlatformDownloader.storageVolumeIdOf(item)
            where != null && where != volumeId
        }

    /**
     * Moves every download's files to [volumeId], in the background of the app, reporting through
     * [storageMigration]. Needs no download to be running. [onResult] is called when it ends.
     */
    fun startMoveToStorage(
        volumeId: String,
        onResult: (StorageMoveResult) -> Unit,
        /** Only these downloads, in either direction between device and drive. Null moves all that belong there. */
        ids: Set<String>? = null,
    ) {
        if (storageJob?.isActive == true) {
            onResult(StorageMoveResult.Busy)
            return
        }
        storageJob = storageScope.launch { onResult(moveLock.withLock { moveToStorage(volumeId, ids) }) }
    }

    /** The move carries on; its progress shows in the list and the notification. */
    fun hideStorageMove() {
        _storageMigration.update { it.copy(hidden = true) }
    }

    fun showStorageMove() {
        _storageMigration.update { it.copy(hidden = false) }
    }

    fun cancelStorageMove() {
        storageJob?.cancel()
    }

    private suspend fun moveToStorage(volumeId: String, ids: Set<String>?): StorageMoveResult {
        ensureLoaded()
        // What is being deleted still takes up room.
        awaitDeletes()
        DownloadsDrive.updateSpace()
        val target = DownloadsPlatformDownloader.storageVolumes().firstOrNull { it.id == volumeId }
            ?: return StorageMoveResult.NotConnected
        // Moving everything moves unfinished files too, so nothing may be writing them.
        if (ids == null && _uiState.value.items.any { it.status == DownloadStatus.Downloading }) {
            return StorageMoveResult.ActiveDownloads
        }
        // Looking for the files is slow, so not while the list is locked.
        val (owner, listed) = locked { listProfileId to _uiState.value.items }
        val toMove = if (ids == null) {
            downloadsOutsideStorage(listed, volumeId)
        } else {
            listed.filter { item ->
                item.id in ids && item.status == DownloadStatus.Completed &&
                    DownloadsPlatformDownloader.storageVolumeIdOf(item) != volumeId
            }
        }
        if (toMove.isEmpty()) return StorageMoveResult.Done(moved = 0, failed = 0)
        val totalBytes = toMove.sumOf { it.totalBytes ?: it.downloadedBytes }
        if (target.sizeKnown && target.freeBytes < totalBytes + STORAGE_SAFETY_MARGIN_BYTES) {
            return StorageMoveResult.NotEnoughSpace(neededBytes = totalBytes, freeBytes = target.freeBytes)
        }

        _storageMigration.value = StorageMigrationState(running = true, totalBytes = totalBytes, totalItems = toMove.size)
        DownloadsPlatformDownloader.onStorageMoveStarted()
        var moved = 0
        var failed = 0
        val job = currentCoroutineContext()
        val reports = ProgressThrottle(MOVE_PROGRESS_INTERVAL_MS)
        var unreported = 0L
        fun report(bytes: Long, now: Boolean = false) {
            unreported += bytes
            if (!now && !reports.isDue(DownloadsClock.nowEpochMs())) return
            reports.restart(DownloadsClock.nowEpochMs())
            _storageMigration.update { it.copy(movedBytes = it.movedBytes + unreported) }
            unreported = 0L
        }
        try {
            for (item in toMove) {
                job.ensureActive()
                if (_uiState.value.items.none { it.id == item.id }) continue
                _storageMigration.update { it.copy(currentTitle = item.episodeTitle?.takeIf(String::isNotBlank) ?: item.title) }
                try {
                    // Cancelling stops the copying. Once a video is copied the list must hear where it is, so
                    // the rest is not cut short.
                    val listedMove = withContext(NonCancellable) {
                        val updated = DownloadsPlatformDownloader.moveToVolume(item, volumeId) { bytes ->
                            job.ensureActive()
                            report(bytes)
                        }
                        finishMove(owner, item, updated)
                    }
                    if (!listedMove) continue
                    moved++
                } catch (error: CancellationException) {
                    throw error
                } catch (error: Throwable) {
                    failed++
                }
                report(0L, now = true)
                _storageMigration.update { it.copy(doneItems = it.doneItems + 1) }
            }
            if (ids == null && !isDriveVolumeId(volumeId) && owner == listProfileId) forgetChosenStorage()
        } finally {
            // Even when stopped part-way, point finished downloads at the files where they are now.
            withContext(NonCancellable) {
                val found = _uiState.value.items.mapNotNull { item ->
                    normalizeCompletedLocalFileUri(item).takeIf { it != item }?.let { item to it }
                }.toMap()
                locked {
                    val fixed = _uiState.value.items.map { found[it] ?: it }
                    if (fixed != _uiState.value.items) {
                        publish(fixed)
                        persist()
                    }
                }
                _storageMigration.value = StorageMigrationState()
                DownloadsDrive.refresh()
            }
        }
        return StorageMoveResult.Done(moved = moved, failed = failed)
    }

    /**
     * After everything was moved to the setting's storage, the unfinished downloads follow the setting too.
     * Those on a storage that is gone were not moved, and go on waiting for it.
     */
    private fun forgetChosenStorage(): Unit = locked {
        val updated = _uiState.value.items.map { item ->
            val onDevice = item.driveId == null && item.moveToDriveId == null
            if (item.status != DownloadStatus.Completed && onDevice && !needsMissingStorage(item)) item.copy(chosenStorageId = null) else item
        }
        if (updated != _uiState.value.items) {
            publish(updated)
            persist()
        }
    }

    /**
     * Points the list of profile [owner], which may no longer be the one on screen, at where a move left
     * a download. False when the user deleted the download meanwhile; the copy made of it is removed then.
     */
    private fun finishMove(owner: Int, source: DownloadItem, moved: DownloadItem): Boolean {
        val fromDrive = source.driveId != null && moved.driveId == null
        // The list first and the files after it: deleting from a drive is slow, and the screens wait for the lock.
        val listed = listMoved(owner, source, moved, fromDrive)
        when {
            !listed -> {
                if (moved.localFileUri != source.localFileUri) DownloadsPlatformDownloader.removeFile(moved.localFileUri)
                DownloadsPlatformDownloader.removePartialFile(moved.fileName)
            }
            fromDrive -> {
                writeRecord(moved)
                DownloadsPlatformDownloader.removeFile(source.localFileUri)
            }
        }
        if (source.driveId != null || moved.driveId != null) DownloadsDrive.updateSpace()
        return listed
    }

    private fun listMoved(owner: Int, source: DownloadItem, moved: DownloadItem, fromDrive: Boolean): Boolean = locked {
        val onScreen = hasLoaded && owner == loadedProfileId
        val payload = if (onScreen) "" else DownloadsStorage.loadPayload(owner).orEmpty()
        val items = if (onScreen) _uiState.value.items else DownloadsCodec.decodeItems(payload)
        val current = items.firstOrNull { it.id == source.id }
        // A drive's videos are in no profile's saved list.
        if (current == null && (onScreen || !fromDrive)) return false
        when {
            !onScreen -> {
                val relocated = if (fromDrive || current == null) moved else current.movedAs(source, moved)
                val updated = items.filterNot { it.id == moved.id } + relocated
                DownloadsStorage.savePayload(
                    owner,
                    DownloadsCodec.encodeItems(updated.filterNot { it.isOnDriveLibrary }, DownloadsCodec.decodeSnapshots(payload)),
                )
            }
            // The device copy is listed before the drive's is deleted, so the title never drops out of the
            // list in between, which also holds if the drive was pulled right after the copy.
            fromDrive -> {
                publish(items.map { if (it.id == moved.id) moved else it })
                persist()
            }
            else -> mutateItem(source.id) { it.movedAs(source, moved) }
        }
        true
    }

    private fun DownloadItem.movedAs(source: DownloadItem, moved: DownloadItem): DownloadItem = when {
        moved.localFileUri != source.localFileUri ->
            copy(localFileUri = moved.localFileUri, driveId = moved.driveId, moveToDriveId = null)
        // Its files are on the new storage now, whatever was chosen for it before.
        source.status != DownloadStatus.Completed && moveToDriveId == null -> copy(chosenStorageId = null)
        else -> this
    }

    /** Deletes every download of a title, finished or not, along with the details saved for it. */
    fun deleteTitleDownloads(parentMetaId: String): Int = locked {
        ensureLoaded()
        val showId = parentMetaId.trim()
        return removeDownloads(_uiState.value.items.filter { it.parentMetaId.trim() == showId })
    }

    /** Deletes everything a deleted profile had downloaded to this device. Copies on a drive are kept. */
    fun removeProfile(profileId: Int): Unit = locked {
        if (hasLoaded && profileId == loadedProfileId) {
            removeDownloads(_uiState.value.items.filterNot { it.isOnDriveLibrary })
        } else {
            removeFiles(savedItems(profileId))
        }
        DownloadsStorage.savePayload(profileId, null)
    }

    /** Cancels downloads that belong to other profiles than the active one, by their file names. */
    fun cancelOtherProfilesDownloads(fileNames: Set<String>): Unit = locked {
        if (fileNames.isEmpty()) return@locked
        (1..MAX_PROFILES).filter { it != listProfileId }.forEach { profileId ->
            val payload = DownloadsStorage.loadPayload(profileId).orEmpty()
            val (cancelled, kept) = DownloadsCodec.decodeItems(payload).partition { it.fileName in fileNames }
            if (cancelled.isEmpty()) return@forEach
            removeFiles(cancelled)
            val titles = kept.mapTo(hashSetOf()) { it.parentMetaId }
            val snapshots = DownloadsCodec.decodeSnapshots(payload).filterKeys { it in titles }
            DownloadsStorage.savePayload(profileId, DownloadsCodec.encodeItems(kept, snapshots))
        }
    }

    private fun savedItems(profileId: Int): List<DownloadItem> =
        DownloadsCodec.decodeItems(DownloadsStorage.loadPayload(profileId).orEmpty())

    /** Stops and deletes downloads that are not in the list on screen. */
    private fun removeFiles(items: List<DownloadItem>) {
        val onDevice = items.filterNot { it.isOnDriveLibrary }
        deleteFilesLater(onDevice)
        onDevice.filter { it.status != DownloadStatus.Completed }
            .forEach { DownloadsPlatformDownloader.removePartialFile(it.fileName) }
    }

    /** Videos that left the list and are still to be deleted, by address. Kept on disk until they are gone. */
    private val pendingDeletes = linkedMapOf<String, PendingDelete>()
    private var deleteJob: Job? = null
    private var pendingDeletesRead = false

    /** Where files are written and deleted one after the other, away from the main thread. */
    private val fileScope = CoroutineScope(SupervisorJob() + Dispatchers.Default.limitedParallelism(1))

    /**
     * Deletes the videos of [items] in the background. A USB drive takes a moment for each, during which
     * neither the main thread nor [stateLock] may be held up, or Android closes the app.
     */
    private fun deleteFilesLater(items: List<DownloadItem>): Unit = locked {
        val added = items.mapNotNull { item ->
            item.localFileUri?.let { PendingDelete(it, item.fileName, item.driveId) }
        }
        if (added.isEmpty()) return@locked
        added.forEach { pendingDeletes[it.uri] = it }
        DownloadsStorage.savePendingDeletes(DownloadsCodec.encodePendingDeletes(pendingDeletes.values.toList()))
        startDeleting()
    }

    /** Goes on with what the end of the app cut short. */
    private fun resumeDeletes(): Unit = locked {
        if (pendingDeletesRead) return@locked
        pendingDeletesRead = true
        DownloadsCodec.decodePendingDeletes(DownloadsStorage.loadPendingDeletes().orEmpty())
            .forEach { pendingDeletes[it.uri] = it }
        if (pendingDeletes.isNotEmpty()) startDeleting()
    }

    private fun startDeleting(): Unit = locked {
        if (deleteJob == null) deleteJob = fileScope.launch { deletePendingFiles() }
    }

    private suspend fun awaitDeletes() {
        locked { deleteJob }?.join()
    }

    private suspend fun deletePendingFiles() {
        var failedOnDrive = 0
        var touchedDrive = false
        // On a card or drive that is gone; their turn comes when it is back (see onDriveChanged).
        val waiting = hashSetOf<String>()
        while (true) {
            val next = locked {
                pendingDeletes.values.firstOrNull { it.uri !in waiting }.also { if (it == null) deleteJob = null }
            } ?: break
            val gone = runCatching {
                val uri = DownloadsPlatformDownloader.resolveLocalFileUri(next.uri, next.fileName) ?: next.uri
                DownloadsPlatformDownloader.removeFile(uri)
            }.getOrDefault(false)
            if (!gone && DownloadsPlatformDownloader.isOnDisconnectedStorage(next.uri)) {
                waiting += next.uri
                continue
            }
            runCatching { DownloadsPlatformDownloader.removePartialFile(next.fileName) }
            if (next.driveId != null) {
                touchedDrive = true
                if (!gone) failedOnDrive++
            }
            locked {
                pendingDeletes.remove(next.uri)
                DownloadsStorage.savePendingDeletes(DownloadsCodec.encodePendingDeletes(pendingDeletes.values.toList()))
            }
        }
        if (touchedDrive) DownloadsDrive.refresh()
        // What could not be deleted is still on the drive, so it is listed again.
        if (failedOnDrive > 0) onDriveChanged(DownloadsDrive.state.value)
        locked {
            // Only now is there more room.
            _uiState.value = _uiState.value.copy(storageRevision = _uiState.value.storageRevision + 1)
            if (hasLoaded) resumeWaitingForSpace()
        }
        if (failedOnDrive > 0) NuvioToastController.show(getString(Res.string.downloads_delete_from_drive_failed, failedOnDrive))
    }

    /** Deletes the given downloads and their files, leaving the rest of the title alone. */
    fun deleteDownloads(downloadIds: Set<String>): Int = locked {
        ensureLoaded()
        return removeDownloads(_uiState.value.items.filter { it.id in downloadIds })
    }

    /** Stops the given downloads and removes them with their files. Returns how many there were. */
    private fun removeDownloads(targets: List<DownloadItem>): Int = locked {
        if (targets.isEmpty()) return 0
        targets.forEach { item ->
            activeHandles.remove(item.id)?.cancel()
            startQueue.remove(item.id)
            // A finished one has no partial file to stop; its leftovers go together with the video.
            if (item.status != DownloadStatus.Completed || item.localFileUri == null) {
                DownloadsPlatformDownloader.removePartialFile(item.fileName)
            }
        }
        deleteFilesLater(targets)
        val removedIds = targets.mapTo(hashSetOf()) { it.id }
        driveItems = driveItems.filterNot { it.id in removedIds }
        publish(_uiState.value.items.filterNot { it.id in removedIds })
        persist()
        pumpQueue()
        resumeWaitingForSpace()
        return targets.size
    }

    /**
     * Writes a small record of a finished download next to its file, so the download list can be
     * rebuilt from the files alone. It lives in the same side folder as the subtitles and goes with it.
     */
    private fun writeRecord(item: DownloadItem) {
        if (item.driveId != null) return
        val uri = DownloadsPlatformDownloader.resolveLocalFileUri(item.localFileUri, item.fileName) ?: return
        runCatching { DownloadSubtitleStorage(uri).write(RECORD_FILE_NAME, DownloadsCodec.encodeItem(item)) }
    }

    private fun readRecord(uri: String): DownloadItem? =
        runCatching { DownloadSubtitleStorage(uri).read(RECORD_FILE_NAME) }.getOrNull()
            ?.let(DownloadsCodec::decodeItem)

    /**
     * Brings the download list in line with the files on the device: drops finished downloads whose
     * video is gone, restores downloads whose video is there with a saved record, and cleans up
     * leftover partial files and side folders. Videos that cannot be identified are never deleted.
     */
    suspend fun verifyAgainstDisk(): DownloadsVerifyResult = withContext(Dispatchers.Default) {
        ensureLoaded()
        // Drive titles are listed from their drive, so there is nothing to check for them here.
        val items = _uiState.value.items.filterNot { it.isOnDriveLibrary }

        // Finished downloads whose video file no longer exists.
        val withoutFile = items.filter { item ->
            item.status == DownloadStatus.Completed &&
                DownloadsPlatformDownloader.resolveLocalFileUri(item.localFileUri, item.fileName) == null
        }
        // A file on an SD card that is taken out is not gone: leave those downloads alone.
        val (unavailable, missing) = withoutFile.partition { item ->
            DownloadsPlatformDownloader.isOnDisconnectedStorage(item.localFileUri)
        }
        missing.forEach { DownloadsPlatformDownloader.removePartialFile(it.fileName) }
        val missingIds = missing.mapTo(hashSetOf()) { it.id }
        val kept = items.filterNot { it.id in missingIds }

        // Keep a record next to every finished video that has one missing.
        kept.filter { it.status == DownloadStatus.Completed }.forEach { item ->
            val uri = DownloadsPlatformDownloader.resolveLocalFileUri(item.localFileUri, item.fileName) ?: return@forEach
            if (runCatching { DownloadSubtitleStorage(uri).read(RECORD_FILE_NAME) }.getOrNull() == null) writeRecord(item)
        }

        // Videos on disk that the list does not know: restore them from their record.
        val entries = DownloadsPlatformDownloader.listDownloadEntries()
        // Every profile keeps its files in this one folder. Read after the folder, so a download started
        // while this runs is known too.
        val knownFiles = filesOfOtherProfiles() + DownloadsPlatformDownloader.fileNamesInTransfer() + kept.map { it.fileName } +
            // One that is being deleted is not to be restored.
            locked { pendingDeletes.values.map { it.fileName } } +
            _uiState.value.items.filterNot { it.id in missingIds }.map { it.fileName }
        val knownKeys = kept.mapTo(hashSetOf()) { it.logicalContentKey }
        val restored = mutableListOf<DownloadItem>()
        var unmatched = 0
        for (name in entries) {
            if (name.endsWith(".part") || name.endsWith(".subtitles") || name.endsWith(".artwork")) continue
            if (name in knownFiles) continue
            val uri = DownloadsPlatformDownloader.resolveLocalFileUri(null, name)
            val record = uri?.let(::readRecord)
            if (uri == null || record == null) {
                unmatched++
                continue
            }
            val item = record.copy(
                fileName = name,
                localFileUri = uri,
                status = DownloadStatus.Completed,
                errorMessage = null,
            )
            if (item.logicalContentKey in knownKeys) {
                unmatched++
                continue
            }
            knownKeys += item.logicalContentKey
            restored += item
        }

        // Partial files and side folders whose video is not part of any download.
        var cleaned = 0
        val leftoverBases = entries.mapNotNull { name ->
            when {
                name.endsWith(".part") -> name.removeSuffix(".part")
                name.endsWith(".subtitles") -> name.removeSuffix(".subtitles")
                name.endsWith(".artwork") -> name.removeSuffix(".artwork")
                else -> null
            }
        }.distinct()
        for (base in leftoverBases) {
            // The second is a restored or an unidentified video: leave its folders.
            if (base in knownFiles || base in entries) continue
            DownloadsPlatformDownloader.removePartialFile(base)
            cleaned++
        }

        // Apply to whatever the list is now, as downloads may have moved on while this ran.
        if (missingIds.isNotEmpty() || restored.isNotEmpty()) {
            locked {
                publish(_uiState.value.items.filterNot { it.id in missingIds } + restored)
                persist()
            }
        }
        DownloadsVerifyResult(
            removedRecords = missingIds.size,
            restoredRecords = restored.size,
            cleanedLeftovers = cleaned,
            unmatchedFiles = unmatched,
            unavailableFiles = unavailable.size,
        )
    }

    private fun filesOfOtherProfiles(): Set<String> =
        (1..MAX_PROFILES).filter { it != listProfileId }
            .flatMap(::savedItems)
            .mapTo(hashSetOf()) { it.fileName }

    /** Moves one unfinished download to where another one is, as when it is dragged over it. */
    fun moveDownload(fromId: String, toId: String): Unit = locked {
        ensureLoaded()
        val items = _uiState.value.items.toMutableList()
        val from = items.indexOfFirst { it.id == fromId }
        val to = items.indexOfFirst { it.id == toId }
        if (from < 0 || to < 0 || from == to) return
        items.add(to, items.removeAt(from))
        publish(items)
        persist()
        syncPlatformPriority()
    }

    /** Puts one unfinished download first in line. A running download is not interrupted. */
    fun moveToTop(downloadId: String): Unit = locked {
        ensureLoaded()
        val items = _uiState.value.items.toMutableList()
        val from = items.indexOfFirst { it.id == downloadId }
        if (from < 0 || items[from].status == DownloadStatus.Completed) return
        val item = items.removeAt(from)
        items.add(items.indexOfFirst { it.status != DownloadStatus.Completed }.coerceAtLeast(0), item)
        publish(items)
        persist()
        syncPlatformPriority()
    }

    /** Puts every unfinished download of a show first in line, first episode first. */
    fun moveSeriesToTop(parentMetaId: String): Unit = locked {
        ensureLoaded()
        val showId = parentMetaId.trim()
        val items = _uiState.value.items.toMutableList()
        val series = items
            .filter { it.status != DownloadStatus.Completed && it.parentMetaId.trim() == showId }
            .sortedForSeriesDownloads()
        if (series.isEmpty()) return
        val seriesIds = series.mapTo(hashSetOf()) { it.id }
        items.removeAll { it.id in seriesIds }
        items.addAll(items.indexOfFirst { it.status != DownloadStatus.Completed }.coerceAtLeast(0), series)
        publish(items)
        persist()
        syncPlatformPriority()
    }

    private fun loadFromDisk(): Unit = locked {
        _maxConcurrentDownloads.value = DownloadsStorage.loadMaxConcurrentDownloads()
            ?.coerceIn(MIN_CONCURRENT_DOWNLOADS, MAX_CONCURRENT_DOWNLOADS)
            ?: DEFAULT_MAX_CONCURRENT_DOWNLOADS
        _saveFullEpisodeList.value = DownloadsStorage.loadSaveFullEpisodeList() ?: true
        _preferredResolution.value = DownloadsStorage.loadPreferredResolution()?.takeIf { it in PREFERRED_RESOLUTION_CHOICES } ?: 0
        startQueue.clear()
        _hasUnseenCompleted.value = false
        hasLoaded = true
        loadedProfileId = ProfileRepository.activeProfileId
        finishedOnDrive = emptyList()
        resumeDeletes()
        // Also reached by picking a profile, so the drive is watched from here.
        observeDrive()
        val payload = DownloadsStorage.loadPayload(loadedProfileId).orEmpty().trim()
        episodeSnapshots = if (_saveFullEpisodeList.value) DownloadsCodec.decodeSnapshots(payload) else emptyMap()
        if (payload.isEmpty()) {
            _uiState.value = DownloadsUiState(mergeDriveLibrary(emptyList(), driveItems))
            notifyLiveStatusPlatform()
            return
        }

        var shouldPersistNormalized = false
        val normalized = DownloadsCodec.decodeItems(payload)
            .map { item ->
                val statusNormalized = DownloadsPlatformDownloader.restoreItem(item)

                val localUriNormalized = normalizeCompletedLocalFileUri(statusNormalized)
                if (localUriNormalized != item) {
                    shouldPersistNormalized = true
                }
                localUriNormalized
            }

        // A download that reached a drive is listed from the drive, not from what was saved here.
        _uiState.value = DownloadsUiState(mergeDriveLibrary(normalized.filterNot { it.isOnDriveLibrary }, driveItems))
        notifyLiveStatusPlatform()
        // A download that finished in the background as a few bytes is rejected the same way.
        val tooSmall = normalized.filter { it.status == DownloadStatus.Completed && it.downloadedBytes in 1 until MIN_VIDEO_BYTES }
        tooSmall.forEach { rejectTooSmall(it.id, it.localFileUri) }
        if (shouldPersistNormalized || tooSmall.isNotEmpty()) {
            persist()
        }
        // One that finished with the app closed has the copy it replaced still next to it.
        _uiState.value.items
            .filter { it.status == DownloadStatus.Completed && !it.isOnDriveLibrary && it !in tooSmall }
            .flatMap { replacedCopies(_uiState.value.items, it) }
            .distinctBy { it.id }
            .let(::removeDownloads)
        finishedOnDrive = normalized.filter { it.isOnDriveLibrary }
        removeCopiesReplacedOnDrive()
        normalized.filter { it.status == DownloadStatus.Downloading && it.id !in activeHandles }
            .forEach(::startDownload)
        resumeWaitingForStorage()
        resumeWaitingForSpace()
    }

    /** Queues a download; it starts once fewer than the concurrent download limit are running. */
    private fun startDownload(item: DownloadItem): Unit = locked {
        if (item.id in activeHandles || item.id in startQueue) return
        startQueue.addLast(item.id)
        pumpQueue()
    }

    private fun pumpQueue(): Unit = locked {
        // The list order is the priority order, so the first waiting download in the list starts next.
        // Where the platform keeps the queue itself (Android), everything is handed over at once.
        val capacity = if (DownloadsPlatformDownloader.managesQueue) Int.MAX_VALUE else _maxConcurrentDownloads.value
        while (activeHandles.size < capacity) {
            val item = _uiState.value.items.firstOrNull { candidate ->
                candidate.id in startQueue &&
                    candidate.status == DownloadStatus.Downloading &&
                    candidate.id !in activeHandles
            } ?: break
            startQueue.remove(item.id)
            launchDownload(item)
        }
        val items = _uiState.value.items
        startQueue.removeAll { id -> items.none { it.id == id && it.status == DownloadStatus.Downloading } }
        val queued = startQueue.toSet()
        if (_uiState.value.queuedIds != queued) {
            _uiState.value = _uiState.value.copy(queuedIds = queued)
        }
    }

    private fun launchDownload(item: DownloadItem): Unit = locked {
        val request = DownloadPlatformRequest(item)

        val handle = DownloadsPlatformDownloader.start(
            request = request,
            onProgress = { downloadedBytes, totalBytes ->
                mutateItem(item.id, progressOnly = true) { current ->
                    if (current.status != DownloadStatus.Downloading) {
                        current
                    } else {
                        current.copy(
                            downloadedBytes = downloadedBytes.coerceAtLeast(0L),
                            totalBytes = totalBytes?.takeIf { it > 0L },
                            updatedAtEpochMs = DownloadsClock.nowEpochMs(),
                            errorMessage = null,
                        )
                    }
                }
            },
            onSuccess = { localFileUri, totalBytes ->
                forgetHandle(item.id)
                val finalBytes = totalBytes?.takeIf { it > 0L }
                    ?: _uiState.value.items.firstOrNull { it.id == item.id }?.downloadedBytes
                    ?: 0L
                if (finalBytes < MIN_VIDEO_BYTES) {
                    // Not a video: a loading or "not cached" reply the add-on served in its place.
                    rejectTooSmall(item.id, localFileUri)
                } else {
                    var completed: DownloadItem? = null
                    mutateItem(item.id) { current ->
                        if (current.status != DownloadStatus.Downloading) return@mutateItem current
                        current.copy(
                            status = DownloadStatus.Completed,
                            localFileUri = localFileUri,
                            downloadedBytes = if (totalBytes != null && totalBytes > 0L) {
                                totalBytes
                            } else {
                                current.downloadedBytes
                            },
                            totalBytes = totalBytes?.takeIf { it > 0L } ?: current.totalBytes,
                            errorMessage = null,
                            updatedAtEpochMs = DownloadsClock.nowEpochMs(),
                        ).also { completed = it }
                    }
                    completed?.let { finished -> fileScope.launch { writeRecord(finished) } }
                    completed?.let(::removeReplacedCopies)
                    movePendingToDrive()
                }
                pumpQueue()
            },
            onFailure = { message ->
                forgetHandle(item.id)
                mutateItem(item.id) { current ->
                    if (current.status != DownloadStatus.Downloading) {
                        current
                    } else {
                        current.copy(
                            status = DownloadStatus.Failed,
                            errorMessage = message.ifBlank { runBlocking { getString(Res.string.download_failed) } },
                            updatedAtEpochMs = DownloadsClock.nowEpochMs(),
                        )
                    }
                }
                pumpQueue()
            },
            onPaused = {
                forgetHandle(item.id)
                mutateItem(item.id) { current ->
                    if (current.status != DownloadStatus.Downloading) return@mutateItem current
                    // The platform knows why it stopped, when it was not the user.
                    val why = DownloadsPlatformDownloader.restoreItem(current)
                    current.copy(
                        status = DownloadStatus.Paused,
                        errorMessage = null,
                        waitingForDrive = why.waitingForDrive,
                        waitingForSpace = why.waitingForSpace,
                    )
                }
                pumpQueue()
            },
        )

        activeHandles[item.id] = handle
    }

    private fun forgetHandle(downloadId: String): Unit = locked { activeHandles.remove(downloadId) }

    /** Deletes the older finished copies of a title that [finished] was downloaded to replace. */
    private fun removeReplacedCopies(finished: DownloadItem) {
        // The list leaves out a drive's older copy as soon as the new one is there, so look at the drive's too.
        removeDownloads(locked { replacedCopies((_uiState.value.items + driveItems).distinctBy { it.id }, finished) })
    }

    /**
     * A "finished" file under [MIN_VIDEO_BYTES] is not a video, usually an add-on's loading page or an
     * uncached file. It is deleted and the download fails with a message, so another stream can be tried.
     */
    private fun rejectTooSmall(downloadId: String, localFileUri: String?) {
        val item = _uiState.value.items.firstOrNull { it.id == downloadId }
        storageScope.launch {
            val message = getString(Res.string.downloads_error_too_small)
            // Before it can be retried, as that writes to the same file.
            runCatching {
                DownloadsPlatformDownloader.removeFile(localFileUri)
                item?.let { DownloadsPlatformDownloader.removePartialFile(it.fileName) }
                if (item?.driveId != null) DownloadsDrive.refresh()
            }
            failTooSmall(downloadId, message)
            NuvioToastController.show(message)
        }
    }

    private fun failTooSmall(downloadId: String, message: String) {
        mutateItem(downloadId) { current ->
            current.copy(
                status = DownloadStatus.Failed,
                localFileUri = null,
                downloadedBytes = 0L,
                totalBytes = null,
                errorMessage = message,
                updatedAtEpochMs = DownloadsClock.nowEpochMs(),
            )
        }
    }

    /** With [progressOnly] the change is shown right away but saved only every few seconds. */
    private fun mutateItem(
        downloadId: String,
        progressOnly: Boolean = false,
        transform: (DownloadItem) -> DownloadItem,
    ): Unit = locked {
        var changed = false
        val updated = _uiState.value.items.map { item ->
            if (item.id == downloadId) {
                changed = true
                transform(item)
            } else {
                item
            }
        }

        if (changed) {
            publish(updated)
            if (!progressOnly || progressSaves.isDue(DownloadsClock.nowEpochMs())) persist()
        }
    }

    private fun replaceItem(item: DownloadItem): Unit = locked {
        val updated = _uiState.value.items.map { existing ->
            if (existing.id == item.id) item else existing
        }
        publish(updated)
    }

    private fun publish(items: List<DownloadItem>): Unit = locked {
        val previousStatuses = _uiState.value.items.associate { it.id to it.status }
        if (items.any { it.status == DownloadStatus.Completed && previousStatuses[it.id].let { status -> status != null && status != DownloadStatus.Completed } }) {
            _hasUnseenCompleted.value = true
        }
        val shownBefore = _uiState.value.items.filter { it.isOnDriveLibrary }.mapTo(hashSetOf()) { it.id }
        val passed = items.mapTo(hashSetOf()) { it.id }
        val hidden = driveItems.filter { it.id !in shownBefore && it.id !in passed }
        val local = items.filterNot { it.isOnDriveLibrary }
        driveItems = items.filter { it.isOnDriveLibrary } + hidden
        _uiState.value = _uiState.value.copy(
            items = mergeDriveLibrary(local, driveItems),
            queuedIds = startQueue.toSet() + platformQueuedIds(items),
        )
        notifyLiveStatusPlatform()
    }

    private fun platformQueuedIds(items: List<DownloadItem>): Set<String> =
        if (DownloadsPlatformDownloader.managesQueue) {
            items.filter { it.status == DownloadStatus.Downloading && DownloadsPlatformDownloader.isQueued(it.fileName) }
                .mapTo(hashSetOf()) { it.id }
        } else {
            emptySet()
        }

    /** Tells the platform the current priority order, and applies a changed concurrent limit. */
    private fun syncPlatformPriority(): Unit = locked {
        if (!DownloadsPlatformDownloader.managesQueue) return
        DownloadsPlatformDownloader.reprioritize(
            _uiState.value.items.filter { it.status == DownloadStatus.Downloading }.map { it.fileName },
        )
    }

    private fun notifyLiveStatusPlatform() {
        runCatching {
            DownloadsLiveStatusPlatform.onItemsChanged(_uiState.value.items)
        }
    }

    private val progressSaves = ProgressThrottle(PROGRESS_SAVE_INTERVAL_MS)

    private fun persist(): Unit = locked {
        progressSaves.restart(DownloadsClock.nowEpochMs())
        // A show's saved episode list goes with its last download.
        val titlesWithDownloads = _uiState.value.items.mapTo(hashSetOf()) { it.parentMetaId }
        episodeSnapshots = episodeSnapshots.filterKeys { it in titlesWithDownloads }
        DownloadsStorage.savePayload(
            loadedProfileId,
            DownloadsCodec.encodeItems(_uiState.value.items.filterNot { it.isOnDriveLibrary }, episodeSnapshots),
        )
    }

    /** The episode list saved for a show, empty when none is kept. */
    fun savedEpisodes(metaId: String): List<SavedEpisode> =
        if (_saveFullEpisodeList.value) episodeSnapshots[metaId.trim()].orEmpty() else emptyList()

    /**
     * Turns saving of every episode's details on or off. Off drops what was saved, so offline pages go
     * back to listing only the downloaded episodes; on fills it in again from the details pages.
     */
    fun setPreferredResolution(height: Int) {
        ensureLoaded()
        val value = height.takeIf { it in PREFERRED_RESOLUTION_CHOICES } ?: 0
        _preferredResolution.value = value
        DownloadsStorage.savePreferredResolution(value)
    }

    fun setSaveFullEpisodeList(enabled: Boolean): Unit = locked {
        ensureLoaded()
        _saveFullEpisodeList.value = enabled
        DownloadsStorage.saveSaveFullEpisodeList(enabled)
        if (!enabled) {
            episodeSnapshots = emptyMap()
            persist()
        } else {
            backfillEpisodeSnapshots()
        }
    }

    private fun captureEpisodeSnapshot(meta: com.nuvio.app.features.details.MetaDetails): Unit = locked {
        if (!_saveFullEpisodeList.value) return
        val episodes = meta.videos.mapNotNull { video ->
            val season = video.season ?: return@mapNotNull null
            val episode = video.episode ?: return@mapNotNull null
            SavedEpisode(
                id = video.id,
                title = video.title,
                season = season,
                episode = episode,
                released = video.released,
                thumbnail = video.thumbnail,
                overview = video.overview,
                runtime = video.runtime,
            )
        }
        if (episodes.isEmpty() || episodeSnapshots[meta.id.trim()] == episodes) return
        episodeSnapshots = episodeSnapshots + (meta.id.trim() to episodes)
    }

    private var snapshotJob: Job? = null

    /** Fetches the details of downloaded shows that have no saved episode list. Needs the network. */
    private fun backfillEpisodeSnapshots() {
        if (snapshotJob?.isActive == true) return
        val missing = _uiState.value.items
            .filter { it.isEpisode && it.parentMetaId.trim() !in episodeSnapshots }
            .distinctBy { it.parentMetaId }
        if (missing.isEmpty()) return
        snapshotJob = artworkScope.launch {
            for (item in missing) {
                val meta = runCatching { MetaDetailsRepository.fetch(item.parentMetaType, item.parentMetaId) }.getOrNull()
                    ?: continue
                captureEpisodeSnapshot(meta)
            }
            persist()
        }
    }

    private fun nextDownloadId(nowEpochMs: Long): String {
        nextDownloadOrdinal += 1L
        return buildString {
            append(nowEpochMs.toString(36))
            append('_')
            append(nextDownloadOrdinal.toString(36))
        }
    }

    private fun normalizeCompletedLocalFileUri(item: DownloadItem): DownloadItem {
        if (item.status != DownloadStatus.Completed) return item
        val resolvedUri = DownloadsPlatformDownloader.resolveLocalFileUri(
            localFileUri = item.localFileUri,
            destinationFileName = item.fileName,
        ) ?: return item
        return if (resolvedUri != item.localFileUri) {
            item.copy(localFileUri = resolvedUri)
        } else {
            item
        }
    }

    private fun DownloadItem.hasPlayableLocalFile(): Boolean =
        status == DownloadStatus.Completed &&
            DownloadsPlatformDownloader.resolveLocalFileUri(
                localFileUri = localFileUri,
                destinationFileName = fileName,
            ) != null
}

/** A video that is to be deleted. */
@Serializable
internal data class PendingDelete(
    val uri: String,
    val fileName: String,
    /** The drive the video is on, if it is on one. */
    val driveId: String? = null,
)

/** Finished copies of the title [finished] holds that are older than it and in the same place. */
internal fun replacedCopies(items: List<DownloadItem>, finished: DownloadItem): List<DownloadItem> = items.filter {
    it.id != finished.id && it.status == DownloadStatus.Completed &&
        it.logicalContentKey == finished.logicalContentKey &&
        (!it.isOnDriveLibrary || it.driveId == finished.driveId) &&
        it.createdAtEpochMs < finished.createdAtEpochMs
}

@Serializable
private data class StoredDownloadsPayload(
    val items: List<DownloadItem> = emptyList(),
    val episodeSnapshots: Map<String, List<SavedEpisode>> = emptyMap(),
)

internal object DownloadsCodec {
    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    fun decodeItems(payload: String): List<DownloadItem> =
        runCatching {
            json.decodeFromString<StoredDownloadsPayload>(payload).items
        }.getOrDefault(emptyList())

    fun encodeItem(item: DownloadItem): String = json.encodeToString(item)

    fun decodeItem(text: String): DownloadItem? =
        runCatching { json.decodeFromString<DownloadItem>(text) }.getOrNull()

    fun decodeSnapshots(payload: String): Map<String, List<SavedEpisode>> =
        runCatching {
            json.decodeFromString<StoredDownloadsPayload>(payload).episodeSnapshots
        }.getOrDefault(emptyMap())

    fun encodePendingDeletes(deletes: List<PendingDelete>): String? =
        deletes.takeIf { it.isNotEmpty() }?.let { json.encodeToString(it) }

    fun decodePendingDeletes(payload: String): List<PendingDelete> =
        runCatching { json.decodeFromString<List<PendingDelete>>(payload) }.getOrDefault(emptyList())

    fun encodeItems(
        items: Collection<DownloadItem>,
        episodeSnapshots: Map<String, List<SavedEpisode>> = emptyMap(),
    ): String =
        json.encodeToString(
            StoredDownloadsPayload(
                items = items.toList(),
                episodeSnapshots = episodeSnapshots,
            ),
        )
}

private fun sanitizeRequestHeaders(headers: Map<String, String>?): Map<String, String> =
    headers
        .orEmpty()
        .mapNotNull { (key, value) ->
            val normalizedKey = key.trim()
            val normalizedValue = value.trim()
            if (
                normalizedKey.isBlank() ||
                normalizedValue.isBlank() ||
                normalizedKey.equals("Accept-Encoding", ignoreCase = true) ||
                normalizedKey.equals("Range", ignoreCase = true)
            ) {
                null
            } else {
                normalizedKey to normalizedValue
            }
        }
        .toMap()

private fun sanitizeResponseHeaders(headers: Map<String, String>?): Map<String, String> =
    headers
        .orEmpty()
        .mapNotNull { (key, value) ->
            val normalizedKey = key.trim()
            val normalizedValue = value.trim()
            if (normalizedKey.isBlank() || normalizedValue.isBlank()) {
                null
            } else {
                normalizedKey to normalizedValue
            }
        }
        .toMap()

private fun buildLogicalKey(
    parentMetaId: String,
    seasonNumber: Int?,
    episodeNumber: Int?,
): String = if (seasonNumber != null && episodeNumber != null) {
    "${parentMetaId.trim()}|$seasonNumber|$episodeNumber"
} else {
    "${parentMetaId.trim()}|movie"
}

private fun buildFileName(
    title: String,
    seasonNumber: Int?,
    episodeNumber: Int?,
    episodeTitle: String?,
    fallbackTitle: String,
    sourceUrl: String,
    sourceFileName: String?,
    downloadId: String,
): String {
    val baseTitle = if (seasonNumber != null && episodeNumber != null) {
        buildString {
            append(title)
            append(" S")
            append(seasonNumber.toString().padStart(2, '0'))
            append('E')
            append(episodeNumber.toString().padStart(2, '0'))
            if (!episodeTitle.isNullOrBlank()) {
                append(' ')
                append(episodeTitle)
            }
        }
    } else {
        title.ifBlank { fallbackTitle }
    }

    val extension = sourceUrl.fileExtensionFromUrl()
        ?: sourceFileName?.fileExtensionFromUrl()
        ?: "mp4"
    return buildString {
        append(baseTitle.sanitizeFileName().ifBlank { "download" }.take(92))
        append('_')
        append(downloadId)
        append('.')
        append(extension)
    }
}

private fun String.sanitizeFileName(): String =
    trim().replace(Regex("[^A-Za-z0-9._ -]"), "_")

private fun String.fileExtensionFromUrl(): String? {
    val withoutQuery = substringBefore('?').substringBefore('#')
    val suffix = withoutQuery.substringAfterLast('.', missingDelimiterValue = "")
        .lowercase()
        .trim()

    return suffix.takeIf { it.length in 2..5 && it.all(Char::isLetterOrDigit) }
}

private fun String.isSupportedDownloadUrl(): Boolean {
    val normalized = trim().lowercase()
    if (normalized.startsWith("magnet:")) return false
    if (normalized.endsWith(".m3u8") || normalized.contains(".m3u8?")) return false
    if (normalized.endsWith(".mpd") || normalized.contains(".mpd?")) return false
    if (normalized.endsWith(".torrent") || normalized.contains(".torrent?")) return false
    return normalized.startsWith("http://") || normalized.startsWith("https://")
}

/** A finished download smaller than this (1 MiB) is not a real video. */
const val MIN_VIDEO_BYTES = 1024L * 1024L

const val DEFAULT_MAX_CONCURRENT_DOWNLOADS = 3
const val MIN_CONCURRENT_DOWNLOADS = 1
const val MAX_CONCURRENT_DOWNLOADS = 10

private const val RECORD_FILE_NAME = "record.json"

/** What [DownloadsRepository.verifyAgainstDisk] changed. */
data class DownloadsVerifyResult(
    val removedRecords: Int,
    val restoredRecords: Int,
    val cleanedLeftovers: Int,
    val unmatchedFiles: Int,
    /** Downloads on storage that is not connected, which were left alone. */
    val unavailableFiles: Int = 0,
) {
    val changedAnything: Boolean
        get() = removedRecords + restoredRecords + cleanedLeftovers > 0
}

private const val STORAGE_SAFETY_MARGIN_BYTES = 64L * 1024L * 1024L
private const val PROGRESS_SAVE_INTERVAL_MS = 10_000L

/** How often a move between storages reports how far it is. */
private const val MOVE_PROGRESS_INTERVAL_MS = 250L

/** Progress of moving downloads to another storage. */
data class StorageMigrationState(
    val running: Boolean = false,
    val movedBytes: Long = 0L,
    val totalBytes: Long = 0L,
    val doneItems: Int = 0,
    val totalItems: Int = 0,
    val currentTitle: String? = null,
    /** The progress dialog was put away. */
    val hidden: Boolean = false,
)

sealed interface StorageMoveResult {
    data class Done(val moved: Int, val failed: Int) : StorageMoveResult
    data object ActiveDownloads : StorageMoveResult
    data class NotEnoughSpace(val neededBytes: Long, val freeBytes: Long) : StorageMoveResult
    data object NotConnected : StorageMoveResult
    data object Busy : StorageMoveResult
}
