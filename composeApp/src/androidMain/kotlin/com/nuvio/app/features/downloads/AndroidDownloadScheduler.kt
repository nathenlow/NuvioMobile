package com.nuvio.app.features.downloads

import android.app.job.JobInfo
import android.app.job.JobScheduler
import android.content.ComponentName
import android.content.Context
import android.net.Network
import android.os.Build
import android.os.PersistableBundle
import android.os.SystemClock
import androidx.annotation.RequiresApi
import androidx.core.content.ContextCompat
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.workDataOf
import java.io.File
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.ConnectionPool

internal class AndroidDownloadScheduler(val context: Context) {
    val store = AndroidDownloadStore(File(context.filesDir, "download-transfers"))
    /** The folder new downloads go to: the chosen storage, or the private storage by default. */
    val directory: File get() = AndroidDownloadStorage.currentVolume(context).directory
    private val locks = ConcurrentHashMap<String, Mutex>()
    private val cleanupScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    /** Part files left on a storage that was gone when their download was cancelled or sent elsewhere. */
    private val abandoned = context.getSharedPreferences("nuvio_abandoned_parts", Context.MODE_PRIVATE)

    init {
        // The limit is read here, also when a background job runs without the app's screens.
        DownloadsStorage.initialize(context)
        pauseAbandoned()
        val startedAt = System.currentTimeMillis()
        cleanupScope.launch { deleteInterruptedMoves(startedAt) }
        cleanupScope.launch {
            DownloadsDrive.state.map { state -> state.cards + state.drives.map { it.id } }
                .distinctUntilChanged()
                .collect { deleteAbandoned() }
        }
    }

    private val AndroidDownloadTransfer.boundStorageId: String? get() = item.driveId ?: storageId

    @Synchronized
    private fun abandonPart(fileName: String, storageId: String) {
        abandoned.edit().putString(fileName, storageId).apply()
    }

    fun cleanUpAbandoned() {
        cleanupScope.launch { deleteAbandoned() }
    }

    /** Deletes the abandoned part files on the storages that are connected now. */
    internal suspend fun deleteAbandoned() {
        abandoned.all.forEach { (fileName, storage) ->
            val storageId = storage as? String ?: return@forEach
            lock(fileName).withLock {
                val inUse = store.get(fileName)?.boundStorageId == storageId
                val deleted = inUse || if (isDriveVolumeId(storageId)) {
                    DownloadsDrive.root(context, storageId)?.also { DownloadsDrive.deletePartial(context, fileName, it) } != null
                } else {
                    AndroidDownloadStorage.volumes(context).firstOrNull { it.id == storageId }
                        ?.also { deletePartFiles(it.directory, fileName) } != null
                }
                if (deleted) abandoned.edit().remove(fileName).apply()
            }
        }
    }

    private fun deletePartFiles(folder: File, fileName: String) {
        File(folder, "$fileName.part").delete()
        DownloadSubtitleStorage(File(folder, fileName).toURI().toString()).remove()
        DownloadArtworkStorage(File(folder, fileName).toURI().toString()).remove()
    }

    /**
     * Downloads left as running by a force stop have no job any more. Whichever profile they belong to,
     * they would hold on to a place in the queue.
     */
    private fun pauseAbandoned() {
        if (Build.VERSION.SDK_INT < 34) return
        store.transfers.value.values
            .filter { it.item.status == DownloadStatus.Downloading && !it.queued && !hasJob(it) }
            .forEach { transfer ->
                store.update(transfer.item.fileName, transfer.generation) {
                    it.copy(item = stopped(it.item), carrierJobId = null)
                }
            }
    }

    /** Android stops an app that was writing to a card as it is pulled, so the reason is looked up here. */
    private fun stopped(item: DownloadItem): DownloadItem =
        item.copy(status = DownloadStatus.Paused, errorMessage = null, waitingForDrive = !isStorageConnected(item))

    /** The storage a download on the device or a card belongs to, connected or not. */
    fun volumeIdOf(item: DownloadItem): String = AndroidDownloadStorage.volumeIdFor(context, item, startedOn(item))

    /** The storage a download on the device or a card is written to, or null while it is not connected. */
    fun volumeOf(item: DownloadItem): AndroidStorageVolume? =
        AndroidDownloadStorage.volumeFor(context, item, startedOn(item))

    fun isStorageConnected(item: DownloadItem): Boolean =
        item.driveId?.let { DownloadsDrive.root(context, it) != null } ?: (volumeOf(item) != null)

    private fun startedOn(item: DownloadItem): String? =
        store.get(item.fileName)?.takeIf { it.item.id == item.id }?.storageId

    /** The files of a download were moved to [volumeId], so it goes on there. */
    fun onMoved(item: DownloadItem, volumeId: String) {
        val transfer = store.get(item.fileName)?.takeIf { it.item.id == item.id } ?: return
        store.update(item.fileName, transfer.generation) { it.copy(storageId = volumeId) }
    }

    @RequiresApi(34)
    private fun hasJob(transfer: AndroidDownloadTransfer): Boolean =
        jobScheduler.getPendingJob(transfer.carrierJobId ?: transfer.jobId) != null

    /** Copies between two storages that the end of the app cut short. */
    private fun deleteInterruptedMoves(before: Long) {
        AndroidDownloadStorage.volumes(context).forEach { volume ->
            volume.directory.listFiles { file -> file.name.endsWith(MOVING_SUFFIX) && file.lastModified() < before }
                .orEmpty()
                .forEach { it.delete() }
        }
    }

    /** What other running downloads still have to write to the storage [transfer] is saved to. */
    private fun reservedByOthers(transfer: AndroidDownloadTransfer, directory: File): Long =
        store.transfers.value.values
            .filter {
                it.item.fileName != transfer.item.fileName && it.item.status == DownloadStatus.Downloading &&
                    !it.queued && it.item.driveId == transfer.item.driveId &&
                    (it.item.driveId != null || volumeOf(it.item)?.directory == directory)
            }
            .sumOf { other -> other.item.totalBytes?.let { (it - other.item.downloadedBytes).coerceAtLeast(0L) } ?: 0L }

    private fun concurrencyLimit(): Int =
        (DownloadsStorage.loadMaxConcurrentDownloads() ?: DEFAULT_MAX_CONCURRENT_DOWNLOADS)
            .coerceIn(MIN_CONCURRENT_DOWNLOADS, MAX_CONCURRENT_DOWNLOADS)

    private fun runningCount(except: String? = null): Int = store.transfers.value.values.count {
        it.item.status == DownloadStatus.Downloading && !it.queued && it.item.fileName != except
    }

    fun isQueued(fileName: String): Boolean = store.get(fileName)?.let {
        it.queued && it.item.status == DownloadStatus.Downloading
    } == true

    /**
     * Starts a download, or lines it up when the concurrent limit is reached. The waiting line is
     * kept on disk and advanced here, as downloads finish, so it keeps moving with the app closed.
     */
    fun enqueue(item: DownloadItem): AndroidDownloadTransfer {
        val previous = store.get(item.fileName)
        val transfer = store.begin(item)
        val existing = previous?.generation == transfer.generation
        previous?.takeIf { it.item.status != DownloadStatus.Completed }?.boundStorageId
            ?.takeIf { transfer.boundStorageId != null && it != transfer.boundStorageId }?.let { left ->
                abandonPart(item.fileName, left)
                cleanUpAbandoned()
            }
        if (existing && transfer.queued) {
            pump()
            return store.get(item.fileName) ?: transfer
        }
        if (existing && Build.VERSION.SDK_INT >= 34) return transfer
        val waitingLineExists = store.transfers.value.values.any {
            it.queued && it.item.status == DownloadStatus.Downloading && it.item.fileName != item.fileName
        }
        if (!existing && (waitingLineExists || runningCount(except = item.fileName) >= concurrencyLimit())) {
            store.update(item.fileName, transfer.generation) {
                it.copy(queued = true, queueOrder = nextQueueOrder())
            }
            return store.get(item.fileName) ?: transfer
        }
        // One that waited for its storage or for room starts on its own, also with the app out of sight. If
        // Android refuses that, it stays in line until the app is opened.
        val startsByItself = previous?.item?.let { it.waitingForDrive || it.waitingForSpace } == true
        schedule(transfer, existing, strict = !startsByItself)
        return store.get(item.fileName) ?: transfer
    }

    private fun nextQueueOrder(): Long =
        (store.transfers.value.values.maxOfOrNull { it.queueOrder } ?: 0L) + 1L

    /**
     * [strict] is for a download the user just started, where a refusal is reported. When the queue
     * advances on its own it is not strict: Android 14 and up only lets an app start a user-initiated
     * job while it is visible, so a refusal leaves the download waiting for the running job to take it.
     */
    private fun schedule(transfer: AndroidDownloadTransfer, existing: Boolean, strict: Boolean = true) {
        val item = transfer.item
        try {
            if (Build.VERSION.SDK_INT >= 34) {
                val started = try {
                    jobScheduler.schedule(buildJob(transfer)) == JobScheduler.RESULT_SUCCESS
                } catch (error: RuntimeException) {
                    if (strict) throw error
                    false
                }
                if (!started) {
                    check(!strict) { "Android could not start the download. Open the app and try again." }
                    store.update(item.fileName, transfer.generation) { it.copy(queued = true) }
                }
            } else {
                val work = OneTimeWorkRequestBuilder<DownloadsTransferWorker>()
                    .setInputData(workDataOf(FILE_NAME to item.fileName, GENERATION to transfer.generation))
                    .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
                    .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 30, TimeUnit.SECONDS)
                    .build()
                val operation = WorkManager.getInstance(context).enqueueUniqueWork(
                    workName(transfer), if (existing) ExistingWorkPolicy.KEEP else ExistingWorkPolicy.REPLACE, work,
                )
                operation.result.addListener({
                    try {
                        operation.result.get()
                    } catch (error: Exception) {
                        fail(transfer, error)
                        notifyCurrent(item.fileName)
                    }
                }, ContextCompat.getMainExecutor(context))
            }
        } catch (error: Exception) {
            fail(transfer, error)
        }
    }

    /** Starts waiting downloads, first in line first, until the concurrent limit is reached. */
    @Synchronized
    fun pump() {
        val limit = concurrencyLimit()
        var running = runningCount()
        val waiting = store.transfers.value.values
            .filter { it.queued && it.item.status == DownloadStatus.Downloading }
            .sortedBy { it.queueOrder }
        for (candidate in waiting) {
            if (running >= limit) break
            val ready = store.update(candidate.item.fileName, candidate.generation) { it.copy(queued = false) }
                ?: continue
            schedule(ready, existing = false, strict = false)
            running++
        }
    }

    /**
     * Takes the next waiting download, if a slot is free, for the job that is already running to carry
     * on with. A job that has just finished one download may not be allowed to start another job.
     */
    @Synchronized
    internal fun claimNext(jobId: Int): AndroidDownloadTransfer? {
        if (runningCount() >= concurrencyLimit()) return null
        val next = store.transfers.value.values
            .filter { it.queued && it.item.status == DownloadStatus.Downloading }
            .minByOrNull { it.queueOrder } ?: return null
        return store.update(next.item.fileName, next.generation) { it.copy(queued = false, carrierJobId = jobId) }
    }

    /** The unfinished download the job [jobId] was on: its own, or one it went on with. */
    internal fun transferOfJob(jobId: Int, fileName: String, generation: String): AndroidDownloadTransfer? =
        store.get(fileName)?.takeIf { it.generation == generation && isActive(it) }
            ?: store.transfers.value.values.firstOrNull { it.carrierJobId == jobId && isActive(it) }

    /** Sets the waiting line to follow [fileNames], then starts whatever now fits. */
    @Synchronized
    fun reprioritize(fileNames: List<String>) {
        var order = 1L
        for (name in fileNames) {
            val waiting = store.get(name)?.takeIf { it.queued && it.item.status == DownloadStatus.Downloading } ?: continue
            store.update(name, waiting.generation) { it.copy(queueOrder = order) }
            order++
        }
        pump()
    }

    @RequiresApi(34)
    internal fun buildJob(transfer: AndroidDownloadTransfer): JobInfo =
        JobInfo.Builder(transfer.jobId, ComponentName(context, DownloadsTransferJobService::class.java))
            .setUserInitiated(true)
            .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY)
            .setPersisted(true)
            .setEstimatedNetworkBytes(transfer.item.totalBytes ?: JobInfo.NETWORK_BYTES_UNKNOWN.toLong(), 0L)
            .setBackoffCriteria(30_000L, JobInfo.BACKOFF_POLICY_EXPONENTIAL)
            .setExtras(PersistableBundle().apply {
                putString(FILE_NAME, transfer.item.fileName)
                putString(GENERATION, transfer.generation)
            })
            .build()

    @get:RequiresApi(34)
    internal val jobScheduler: JobScheduler by lazy {
        context.getSystemService(JobScheduler::class.java).forNamespace(JOB_NAMESPACE)
    }

    fun restore(item: DownloadItem): DownloadItem {
        // The list knows more about a finished download, such as where it was moved to since.
        if (item.status == DownloadStatus.Completed) return item
        var transfer = store.get(item.fileName)?.takeIf { it.item.id == item.id }
            ?: return if (item.status == DownloadStatus.Downloading) {
                item.copy(status = DownloadStatus.Paused, errorMessage = null)
            } else item
        if (transfer.item.status == DownloadStatus.Downloading && !transfer.queued && Build.VERSION.SDK_INT >= 34 &&
            !hasJob(transfer)) {
            pause(item.fileName)
            transfer = store.get(item.fileName)?.let { paused ->
                store.update(item.fileName, paused.generation) { it.copy(item = stopped(it.item)) }
            } ?: transfer
        }
        // The list also knows when the storage chosen for it was given up by a move.
        return transfer.item.copy(chosenStorageId = item.chosenStorageId)
    }

    fun pause(fileName: String, withAll: Boolean = false) {
        val transfer = store.get(fileName) ?: return
        if (transfer.item.status != DownloadStatus.Downloading) return
        val paused = store.update(fileName, transfer.generation) {
            it.copy(
                item = it.item.copy(status = DownloadStatus.Paused, errorMessage = null),
                queued = false,
                carrierJobId = null,
                pausedWithAll = withAll,
            )
        }
        cancelScheduled(transfer)
        paused?.let { DownloadsLiveStatusPlatform.notifyTransfer(it.item) }
        pump()
    }

    fun remove(fileName: String) {
        val transfer = store.get(fileName)
        transfer?.takeIf { it.item.status != DownloadStatus.Completed && !isStorageConnected(it.item) }
            ?.boundStorageId?.let { abandonPart(fileName, it) }
        store.remove(fileName)
        // The job of a finished download may be carrying another one by now.
        transfer?.takeIf { it.item.status == DownloadStatus.Downloading }?.let(::cancelScheduled)
        transfer?.let { DownloadsLiveStatusPlatform.removeNotification(it.item.id) }
        pump()
        cleanupScope.launch {
            lock(fileName).withLock {
                // Not when it was started again meanwhile, which writes to the same file.
                if (store.get(fileName) == null) {
                    runCatching { DownloadsDrive.deletePartial(context, fileName) }
                    // The files may be on any storage the downloads were kept on.
                    AndroidDownloadStorage.volumes(context).forEach { deletePartFiles(it.directory, fileName) }
                }
            }
        }
    }

    private fun cancelScheduled(transfer: AndroidDownloadTransfer) {
        if (Build.VERSION.SDK_INT >= 34) jobScheduler.cancel(transfer.carrierJobId ?: transfer.jobId)
        else WorkManager.getInstance(context).cancelUniqueWork(workName(transfer))
    }

    suspend fun execute(
        transfer: AndroidDownloadTransfer,
        network: Network? = null,
        onProgress: (AndroidDownloadTransfer) -> Unit,
    ): Boolean = withContext(Dispatchers.IO) {
        // Android 14 and up calls this from the main thread, and a drive is slow to open and to finish a file on.
        try {
            executeTransfer(transfer, network, onProgress)
        } finally {
            // This transfer is done or stopped, so a waiting download can take its place, even with no screen open.
            pump()
        }
    }

    private suspend fun executeTransfer(
        transfer: AndroidDownloadTransfer,
        network: Network?,
        onProgress: (AndroidDownloadTransfer) -> Unit,
    ): Boolean = lock(transfer.item.fileName).withLock {
        val fileName = transfer.item.fileName
        if (!isActive(transfer)) return@withLock false
        // A download continues where it started, even if the chosen storage changed since.
        val storage = volumeOf(transfer.item)
        val driveId = transfer.item.driveId
        val drive = driveId?.let { DownloadsDrive.root(context, it) }
        if (if (driveId != null) drive == null else storage == null) {
            waitForStorage(transfer)
            return@withLock false
        }
        // A download to a drive only needs a folder on the device to stand in for the drive's.
        val directory = (storage ?: AndroidDownloadStorage.currentVolume(context)).directory
        if (drive != null) DriveFiles.bind(context)
        val volume = drive?.directory ?: directory.apply { mkdirs() }
        // A drive that does not report its size cannot be checked.
        fun room(): Long = if (volume.totalSpace <= 0L) Long.MAX_VALUE else volume.usableSpace - FULL_MARGIN_BYTES
        if (room() <= 0L) {
            waitForSpace(transfer)
            return@withLock false
        }
        // For a drive download this only stands in for the video, so subtitles and pictures have a place.
        val destination = if (drive != null) {
            File(DownloadsDrive.shadowDirectory(context, drive.uuid).apply { mkdirs() }, fileName)
        } else {
            File(directory, fileName)
        }
        val client = if (network != null) {
            downloadHttpClient.newBuilder()
                .socketFactory(network.socketFactory)
                .dns { network.getAllByName(it).toList() }
                .connectionPool(ConnectionPool())
                .build()
        } else downloadHttpClient
        try {
            DownloadSubtitles.prepare(transfer.item, destination.toURI().toString())
            DownloadArtwork.prepare(transfer.item, destination.toURI().toString())
            currentCoroutineContext().ensureActive()
            if (!isActive(transfer)) return@withLock false
            var lastProgressAt = 0L
            val target = drive?.let { DriveDownloadTarget(context, it, fileName) }
            val alreadyWritten = target?.partialLength() ?: File(directory, "$fileName.part").length()
            val onHeaders = { total: Long?, validator: String? ->
                updateActive(transfer) {
                    it.copy(
                        validator = validator,
                        storageId = storage?.id?.takeIf { driveId == null },
                        item = it.item.copy(totalBytes = total),
                    )
                }
                // Stop before filling the storage with a video that cannot fit in it, next to the ones under way.
                if (total != null && room() != Long.MAX_VALUE &&
                    total - alreadyWritten > room() - reservedByOthers(transfer, directory)
                ) {
                    throw DownloadNoSpaceException()
                }
                Unit
            }
            val onTransferProgress = { bytes: Long, total: Long? ->
                val now = SystemClock.elapsedRealtime()
                if (now - lastProgressAt >= 1_000L || bytes == total) {
                    lastProgressAt = now
                    val progressed = bytes - alreadyWritten >= RETRY_RESET_BYTES
                    updateActive(transfer) {
                        it.copy(
                            retryCount = if (progressed) 0 else it.retryCount,
                            item = it.item.copy(downloadedBytes = bytes, totalBytes = total),
                        )
                    }?.let(onProgress)
                    if (bytes != total && room() <= 0L) throw DownloadNoSpaceException()
                }
            }
            val torrentSource = transfer.item.torrentSource
            val partial = when {
                target?.isComplete == true || (target == null && destination.isFile) -> destination
                torrentSource != null -> transferTorrentDownload(
                    context = context,
                    item = transfer.item,
                    source = torrentSource,
                    directory = directory,
                    target = target,
                    onHeaders = onHeaders,
                    onProgress = onTransferProgress,
                )
                else -> transferAndroidDownload(
                    item = transfer.item,
                    directory = directory,
                    validator = transfer.validator,
                    client = client,
                    target = target,
                    onHeaders = onHeaders,
                    onProgress = onTransferProgress,
                )
            }
            currentCoroutineContext().ensureActive()
            if (drive != null && target != null) {
                val bytes = target.finish()
                val finished = transfer.item.copy(
                    status = DownloadStatus.Completed,
                    downloadedBytes = bytes,
                    totalBytes = bytes,
                    errorMessage = null,
                    updatedAtEpochMs = System.currentTimeMillis(),
                )
                // Too small to be a video: it is not listed, and the app fails it.
                if (bytes >= MIN_VIDEO_BYTES) DownloadsDrive.publishCompleted(context, drive, finished)
                updateActive(transfer) { current ->
                    current.copy(item = current.item.copy(
                        status = DownloadStatus.Completed,
                        localFileUri = DownloadsDrive.videoUri(context, drive.uuid, fileName).toString(),
                        downloadedBytes = bytes,
                        totalBytes = bytes,
                        errorMessage = null,
                    ))
                }
                DownloadsDrive.refresh()
                return@withLock false
            }
            updateActive(transfer) { current ->
                if (partial != destination && !partial.renameTo(destination)) {
                    throw IOException("Could not finalize the downloaded file")
                }
                val bytes = destination.length()
                current.copy(item = current.item.copy(
                    status = DownloadStatus.Completed,
                    localFileUri = destination.toURI().toString(),
                    downloadedBytes = bytes,
                    totalBytes = bytes,
                    errorMessage = null,
                ))
            }
            false
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            currentCoroutineContext().ensureActive()
            if (!isActive(transfer)) return@withLock false
            if (!isStorageConnected(transfer.item)) {
                waitForStorage(transfer)
                return@withLock false
            }
            if (error is DownloadNoSpaceException || error.message?.contains("ENOSPC") == true || room() <= 0L) {
                waitForSpace(transfer)
                return@withLock false
            }
            val retry = shouldRetryAndroidDownload(error, store.get(fileName)?.retryCount ?: transfer.retryCount)
            if (retry) updateActive(transfer) { it.copy(retryCount = it.retryCount + 1) }
            else fail(transfer, error)
            retry
        } finally {
            if (network != null) withContext(NonCancellable + Dispatchers.IO) { client.connectionPool.evictAll() }
        }
    }

    /** Its card or drive is not there: the download stops, and starts again when that is back. */
    private fun waitForStorage(transfer: AndroidDownloadTransfer) {
        updateActive(transfer) {
            it.copy(
                queued = false,
                item = it.item.copy(status = DownloadStatus.Paused, errorMessage = null, waitingForDrive = true),
            )
        }
    }

    /** The storage is full: the download stops, and starts again when there is room. */
    private fun waitForSpace(transfer: AndroidDownloadTransfer) {
        updateActive(transfer) {
            it.copy(
                queued = false,
                item = it.item.copy(status = DownloadStatus.Paused, errorMessage = null, waitingForSpace = true),
            )
        }
    }

    fun isActive(transfer: AndroidDownloadTransfer): Boolean = store.get(transfer.item.fileName)?.let {
        it.generation == transfer.generation && it.item.status == DownloadStatus.Downloading
    } == true

    fun fail(transfer: AndroidDownloadTransfer, error: Exception) {
        updateActive(transfer) {
            it.copy(item = it.item.copy(status = DownloadStatus.Failed, errorMessage = error.message ?: "Download failed"))
        }
        pump()
    }

    fun notifyCurrent(fileName: String) {
        store.get(fileName)?.let { DownloadsLiveStatusPlatform.notifyTransfer(it.item) }
    }

    private fun updateActive(
        transfer: AndroidDownloadTransfer,
        update: (AndroidDownloadTransfer) -> AndroidDownloadTransfer,
    ): AndroidDownloadTransfer? = store.update(transfer.item.fileName, transfer.generation) {
        if (it.item.status == DownloadStatus.Downloading) {
            update(it).let { changed -> changed.copy(item = changed.item.copy(updatedAtEpochMs = System.currentTimeMillis())) }
        } else it
    }

    private fun lock(fileName: String): Mutex = locks.getOrPut(fileName) { Mutex() }
    private fun workName(transfer: AndroidDownloadTransfer) = "nuvio-download-${transfer.jobId}"

    companion object {
        const val FILE_NAME = "download_file_name"
        const val GENERATION = "download_generation"
        const val JOB_NAMESPACE = "nuvio-downloads"
    }
}

/** Kept free so that a full storage does not break the app itself. */
private const val FULL_MARGIN_BYTES = 64L * 1024L * 1024L

/** The name a file has while it is being copied from one storage to another. */
internal const val MOVING_SUFFIX = ".moving"

/** An attempt that received this much was a working one, so its loss of connection starts the count again. */
private const val RETRY_RESET_BYTES = 1024L * 1024L

private class DownloadNoSpaceException : IOException("Not enough space")

internal fun shouldRetryAndroidDownload(error: Exception, retries: Int): Boolean =
    retries < 4 && when (error) {
        is DownloadHttpException -> error.statusCode == 408 || error.statusCode == 429 || error.statusCode in 500..599
        is IOException -> true
        else -> false
    }
