package com.nuvio.app.features.downloads

import nuvio.composeapp.generated.resources.downloads_storage_move_stopped
import nuvio.composeapp.generated.resources.downloads_storage_move_paused
import nuvio.composeapp.generated.resources.downloads_storage_moving
import kotlinx.coroutines.delay
import platform.Foundation.NSDate
import platform.Foundation.NSNotificationCenter
import platform.Foundation.NSURLVolumeAvailableCapacityForImportantUsageKey
import kotlinx.cinterop.CPointer
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.convert
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.runBlocking
import nuvio.composeapp.generated.resources.Res
import nuvio.composeapp.generated.resources.download_failed
import nuvio.composeapp.generated.resources.downloads_error_finalize_file_failed
import nuvio.composeapp.generated.resources.downloads_error_open_partial_file_failed
import nuvio.composeapp.generated.resources.downloads_error_partial_file_not_open
import nuvio.composeapp.generated.resources.downloads_error_write_partial_file_failed
import nuvio.composeapp.generated.resources.network_request_failed_http
import org.jetbrains.compose.resources.getString
import platform.Foundation.NSData
import platform.Foundation.NSError
import platform.Foundation.NSFileManager
import platform.Foundation.NSHTTPURLResponse
import platform.Foundation.NSHomeDirectory
import platform.Foundation.NSMutableURLRequest
import platform.Foundation.NSOperationQueue
import platform.Foundation.NSURL
import platform.Foundation.NSURLIsExcludedFromBackupKey
import platform.Foundation.NSURLRequestReloadIgnoringLocalCacheData
import platform.Foundation.NSURLResponse
import platform.Foundation.NSURLSession
import platform.Foundation.NSURLSessionConfiguration
import platform.Foundation.NSURLSessionDataDelegateProtocol
import platform.Foundation.NSURLSessionDataTask
import platform.Foundation.NSURLSessionTask
import platform.Foundation.setHTTPMethod
import platform.Foundation.setValue
import platform.Foundation.timeIntervalSince1970
import platform.UIKit.UIApplication
import platform.UIKit.UIBackgroundTaskIdentifier
import platform.UIKit.UIBackgroundTaskInvalid
import platform.darwin.NSObject
import platform.posix.FILE
import platform.posix.fclose
import platform.posix.fflush
import platform.posix.fopen
import platform.posix.fwrite

private const val DOWNLOAD_REQUEST_TIMEOUT_SECONDS = 60.0
private const val TORRENT_DOWNLOAD_REQUEST_TIMEOUT_SECONDS = 5.0 * 60.0
private const val DOWNLOAD_RESOURCE_TIMEOUT_SECONDS = 24.0 * 60.0 * 60.0
internal const val PROGRESS_REPORT_INTERVAL_MS = 500L

/** [DownloadsClock] only counts whole seconds here, too coarse for [PROGRESS_REPORT_INTERVAL_MS]. */
internal fun preciseNowMs(): Long = (NSDate().timeIntervalSince1970 * 1000.0).toLong()

private val backgroundSessionCompletionHandlers = mutableMapOf<String, () -> Unit>()

/** Called by the app delegate when the system wakes the app for finished background downloads. */
fun handleDownloadsBackgroundEvents(
    identifier: String,
    completionHandler: () -> Unit,
) {
    IosBackgroundDownloads.handleBackgroundEvents(identifier, completionHandler)
}

private var torrentBackgroundTask: UIBackgroundTaskIdentifier = UIBackgroundTaskInvalid
private val backgroundPausedTorrentIds = mutableSetOf<String>()

fun pauseDownloadsForAppBackground() {
    val active = DownloadsRepository.uiState.value.items.filter { it.status == DownloadStatus.Downloading }
    // Other downloads run in the background session, so only torrents (served by the in-app engine) pause.
    if (active.none { it.torrentSource != null } || torrentBackgroundTask != UIBackgroundTaskInvalid) return
    torrentBackgroundTask = UIApplication.sharedApplication.beginBackgroundTaskWithName(
        taskName = "nuvio-torrent-downloads",
        expirationHandler = ::pauseTorrentDownloadsForBackground,
    )
}

fun resumeDownloadsForAppForeground() {
    endTorrentBackgroundTask()
    // A drive may have been plugged in or pulled while the app was away.
    DownloadsDrive.refresh()
    DownloadsRepository.movePendingToDrive()
    val pausedIds = backgroundPausedTorrentIds.toList()
    backgroundPausedTorrentIds.clear()
    pausedIds.forEach(DownloadsRepository::resumeDownload)
}

private fun pauseTorrentDownloadsForBackground() {
    DownloadsRepository.uiState.value.items
        .filter { it.status == DownloadStatus.Downloading && it.torrentSource != null }
        .forEach { item ->
            backgroundPausedTorrentIds += item.id
            DownloadsRepository.pauseDownload(item.id)
        }
    endTorrentBackgroundTask()
}

private fun endTorrentBackgroundTask() {
    val task = torrentBackgroundTask
    if (task == UIBackgroundTaskInvalid) return
    torrentBackgroundTask = UIBackgroundTaskInvalid
    UIApplication.sharedApplication.endBackgroundTask(task)
}

@OptIn(ExperimentalForeignApi::class)
internal actual object DownloadsPlatformDownloader {
    actual fun start(
        request: DownloadPlatformRequest,
        onProgress: (downloadedBytes: Long, totalBytes: Long?) -> Unit,
        onSuccess: (localFileUri: String, totalBytes: Long?) -> Unit,
        onFailure: (message: String) -> Unit,
        onPaused: () -> Unit,
    ): DownloadsTaskHandle {
        val torrentSource = request.item.torrentSource
        if (torrentSource == null) {
            // The transfer runs in a background session: it carries on when the app is left or closed.
            IosBackgroundDownloads.start(
                request = request,
                handlers = IosDownloadCallbacks(onProgress = onProgress, onSuccess = onSuccess, onFailure = onFailure),
            )
            return IosBackgroundTaskHandle(request.destinationFileName)
        }

        // Torrents are served by the engine inside the app, so they download in the app itself.
        val job = SupervisorJob()
        val scope = CoroutineScope(job + Dispatchers.Default)
        val handle = IosDownloadsTaskHandle(job)

        scope.launch {
            val downloadsDirectory = downloadsDirectoryPath()
            val destinationPath = "$downloadsDirectory/${request.destinationFileName}"
            val tempPath = "$downloadsDirectory/${request.destinationFileName}.part"

            try {
                DownloadSubtitles.prepare(request.item, NSURL.fileURLWithPath(destinationPath).absoluteString!!)
                DownloadArtwork.prepare(request.item, NSURL.fileURLWithPath(destinationPath).absoluteString!!)
                val totalBytes = transferFromTorrentStream(
                    item = request.item,
                    source = torrentSource,
                    partialBytes = { fileSizeOrNull(tempPath) ?: 0L },
                ) { streamUrl ->
                    downloadToDestination(
                        request = DownloadPlatformRequest(
                            request.item.copy(sourceUrl = streamUrl, sourceHeaders = emptyMap()),
                        ),
                        tempPath = tempPath,
                        destinationPath = destinationPath,
                        handle = handle,
                        onProgress = onProgress,
                    )
                }

                val localFileUri = NSURL.fileURLWithPath(destinationPath).absoluteString ?: "file://$destinationPath"
                val finalSize = fileSizeOrNull(destinationPath)
                onSuccess(localFileUri, totalBytes ?: finalSize)
            } catch (_: CancellationException) {
                handle.cancelNativeTask()
            } catch (error: Throwable) {
                onFailure(error.message ?: runBlocking { getString(Res.string.download_failed) })
            }
        }

        return handle
    }

    actual fun restoreItem(item: DownloadItem): DownloadItem = IosBackgroundDownloads.restore(item)

    actual fun removeFile(localFileUri: String?): Boolean {
        if (localFileUri.isNullOrBlank()) return false
        val path = localFileUri.toLocalPath() ?: return false
        // A file on a drive: never fall back to a device file that happens to share its name.
        if (isDrivePath(path)) return DownloadsDrive.delete(path)
        if (NSFileManager.defaultManager.fileExistsAtPath(path)) {
            return removePathIfExists(path)
        }

        val fileName = path.substringAfterLast('/').takeIf { it.isNotBlank() } ?: return false
        return removePathIfExists("${downloadsDirectoryPath()}/$fileName")
    }

    actual val writesToDrive: Boolean = false

    actual val managesQueue: Boolean = true

    actual fun storageVolumes(): List<DownloadStorageVolume> {
        // No total size for the device: iOS downloads are not second-guessed for space.
        val device = DownloadStorageVolume(
            id = "internal",
            label = "",
            removable = false,
            freeBytes = deviceFreeBytes(downloadsDirectoryPath()),
            totalBytes = 0L,
        )
        return listOf(device) + DownloadsDrive.state.value.drives
    }

    actual fun selectedStorageVolumeId(): String =
        DownloadsStorage.loadStorageVolumeId()?.takeIf(::isDriveVolumeId) ?: "internal"

    actual fun selectStorageVolume(volumeId: String) {
        DownloadsStorage.saveStorageVolumeId(volumeId)
    }

    actual fun storageVolumeIdOf(item: DownloadItem): String? = item.driveId ?: "internal"

    // A download is always written to the device first, and moved to its drive when that is there.
    actual fun boundStorageIdOf(item: DownloadItem): String = item.driveId ?: "internal"

    actual fun isStorageConnected(item: DownloadItem): Boolean = true

    actual fun isOnDisconnectedStorage(localFileUri: String?): Boolean {
        val path = localFileUri?.toLocalPath() ?: return false
        return isDrivePath(path) && DownloadsDrive.rootOf(path) == null
    }

    actual fun onStorageMoveStarted() {
        CoroutineScope(Dispatchers.Main).launch {
            val title = getString(Res.string.downloads_storage_moving)
            val paused = getString(Res.string.downloads_storage_move_paused)
            val stopped = getString(Res.string.downloads_storage_move_stopped)
            postMove("NuvioStorageMoveStarted", mapOf("title" to title, "paused" to paused, "stopped" to stopped))
            while (true) {
                val state = DownloadsRepository.storageMigration.value
                if (!state.running) break
                val fraction = if (state.totalBytes > 0L) state.movedBytes.toDouble() / state.totalBytes else 0.0
                postMove("NuvioStorageMoveProgress", mapOf("fraction" to fraction, "detail" to state.currentTitle.orEmpty()))
                delay(1_000)
            }
            postMove("NuvioStorageMoveEnded", emptyMap<String, Any>())
        }
    }

    actual fun onStorageMoveFinished(message: String) {
        postMove("NuvioStorageMoveFinished", mapOf("message" to message))
    }

    private fun postMove(name: String, values: Map<String, Any>) {
        NSNotificationCenter.defaultCenter.postNotificationName(name, null, values.toMap<Any?, Any?>())
    }

    actual suspend fun moveToVolume(item: DownloadItem, volumeId: String, onBytes: (Long) -> Unit): DownloadItem =
        withContext(Dispatchers.Default) {
            val job = currentCoroutineContext()
            // Time to finish the copy if the app is left while it runs.
            // Ended when its time runs out too, or iOS would close the app.
            var task = UIBackgroundTaskInvalid
            task = UIApplication.sharedApplication.beginBackgroundTaskWithName("nuvio-drive-copy") {
                UIApplication.sharedApplication.endBackgroundTask(task)
                task = UIBackgroundTaskInvalid
            }
            try {
                val source = item.localFileUri?.toLocalPath() ?: return@withContext item
                if (isDriveVolumeId(volumeId)) {
                    if (item.driveId != null) return@withContext item
                    val root = DownloadsDrive.root(volumeId) ?: error("That storage is not connected")
                    val video = resolveLocalFileUri(item.localFileUri, item.fileName)?.toLocalPath() ?: return@withContext item
                    val target = "${root.path}/${item.fileName}"
                    copyVideo(video, target, onBytes) { job.ensureActive() }
                    DownloadsDrive.publish(item, video, root)
                    listOf("", ".subtitles", ".artwork").forEach { removePathIfExists(video + it) }
                    DownloadsDrive.refresh()
                    item.copy(driveId = volumeId, localFileUri = NSURL.fileURLWithPath(target).absoluteString)
                } else {
                    if (item.driveId == null) return@withContext item
                    val target = "${downloadsDirectoryPath()}/${item.fileName}"
                    copyVideo(source, target, onBytes) { job.ensureActive() }
                    listOf(".subtitles", ".artwork").forEach { copySideFolder(source + it, target + it) }
                    item.copy(driveId = null, localFileUri = NSURL.fileURLWithPath(target).absoluteString)
                }
            } finally {
                if (task != UIBackgroundTaskInvalid) UIApplication.sharedApplication.endBackgroundTask(task)
            }
        }

    actual fun isQueued(fileName: String): Boolean = IosBackgroundDownloads.isQueued(fileName)

    actual fun reprioritize(fileNames: List<String>) = IosBackgroundDownloads.reprioritize(fileNames)

    /** Every profile's list is checked instead; the system keeps an unfinished file outside the folder. */
    actual fun fileNamesInTransfer(): Set<String> = emptySet()

    @OptIn(ExperimentalForeignApi::class)
    actual fun listDownloadEntries(): List<String> =
        NSFileManager.defaultManager.contentsOfDirectoryAtPath(downloadsDirectoryPath(), null)
            ?.filterIsInstance<String>()
            .orEmpty()

    actual fun removePartialFile(destinationFileName: String): Boolean {
        val destinationPath = "${downloadsDirectoryPath()}/$destinationFileName"
        DownloadSubtitleStorage(NSURL.fileURLWithPath(destinationPath).absoluteString!!).remove()
        DownloadArtworkStorage(NSURL.fileURLWithPath(destinationPath).absoluteString!!).remove()
        IosBackgroundDownloads.cancelAndForget(destinationFileName)
        return removePathIfExists("$destinationPath.part")
    }

    actual fun resolveLocalFileUri(localFileUri: String?, destinationFileName: String): String? {
        localFileUri?.toLocalPath()?.takeIf(::isDrivePath)?.let { path ->
            return localFileUri.takeIf {
                DownloadsDrive.rootOf(path) != null && NSFileManager.defaultManager.fileExistsAtPath(path)
            }
        }
        localFileUri?.toLocalPath()
            ?.takeIf { NSFileManager.defaultManager.fileExistsAtPath(it) }
            ?.let { path ->
                return NSURL.fileURLWithPath(path).absoluteString ?: "file://$path"
            }

        val fileName = destinationFileName.trim().takeIf { it.isNotBlank() }
            ?: localFileUri?.toLocalPath()?.substringAfterLast('/')?.takeIf { it.isNotBlank() }
            ?: return null
        val currentPath = "${downloadsDirectoryPath()}/$fileName"
        return if (NSFileManager.defaultManager.fileExistsAtPath(currentPath)) {
            NSURL.fileURLWithPath(currentPath).absoluteString ?: "file://$currentPath"
        } else {
            null
        }
    }

    actual fun openDownloadsDirectory(): Boolean {
        val url = NSURL.fileURLWithPath(downloadsDirectoryPath())
        UIApplication.sharedApplication.openURL(
            url = url,
            options = emptyMap<Any?, Any>(),
            completionHandler = null,
        )
        return true
    }
}

private class IosBackgroundTaskHandle(
    private val fileName: String,
) : DownloadsTaskHandle {
    // Stopping keeps what was received, so the download can carry on later; deleting it clears that.
    override fun cancel() = IosBackgroundDownloads.pause(fileName)

    override fun detach(): Boolean {
        IosBackgroundDownloads.detach(fileName)
        return true
    }
}

private class IosDownloadsTaskHandle(
    private val job: Job,
) : DownloadsTaskHandle {
    private var task: NSURLSessionTask? = null
    private var session: NSURLSession? = null

    fun attach(task: NSURLSessionTask, session: NSURLSession) {
        this.task = task
        this.session = session
    }

    override fun cancel() {
        cancelNativeTask()
        job.cancel()
    }

    fun cancelNativeTask() {
        task?.cancel()
        session?.invalidateAndCancel()
        task = null
        session = null
    }
}

internal data class IosDownloadResult(
    val statusCode: Int,
    val contentRange: String?,
    val contentLength: Long?,
)

@OptIn(ExperimentalForeignApi::class)
internal class IosDownloadDelegate(
    private val attemptedRangeRequest: Boolean,
    private val resumeFromBytes: Long,
    private val tempPath: String,
    private val onProgress: (downloadedBytes: Long, totalBytes: Long?) -> Unit,
) : NSObject(), NSURLSessionDataDelegateProtocol {
    private val completion = CompletableDeferred<IosDownloadResult>()
    private var result: IosDownloadResult? = null
    private var fileError: Throwable? = null
    private var outputFile: CPointer<FILE>? = null
    private var startingBytesForResponse = 0L
    private var bytesWrittenForResponse = 0L
    private var totalBytesForResponse: Long? = null
    private val progressReports = ProgressThrottle(PROGRESS_REPORT_INTERVAL_MS)

    suspend fun awaitCompletion(): IosDownloadResult = completion.await()

    override fun URLSession(
        session: NSURLSession,
        dataTask: NSURLSessionDataTask,
        didReceiveResponse: NSURLResponse,
        completionHandler: (Long) -> Unit,
    ) {
        val httpResponse = didReceiveResponse as? NSHTTPURLResponse
        val statusCode = httpResponse?.statusCode?.toInt() ?: 200
        val nextResult = IosDownloadResult(
            statusCode = statusCode,
            contentRange = httpResponse?.valueForHTTPHeaderField("Content-Range"),
            contentLength = httpResponse
                ?.valueForHTTPHeaderField("Content-Length")
                ?.toLongOrNull()
                ?.takeIf { it > 0L },
        )
        result = nextResult

        if (statusCode in 200..299) {
            val isPartialResume = attemptedRangeRequest && statusCode == 206 && resumeFromBytes > 0L
            startingBytesForResponse = if (isPartialResume) resumeFromBytes else 0L
            bytesWrittenForResponse = 0L
            totalBytesForResponse = resolveTotalBytes(
                startingBytes = startingBytesForResponse,
                isPartialResume = isPartialResume,
                contentRangeHeader = nextResult.contentRange,
                contentLength = nextResult.contentLength,
            )

            outputFile = fopen(tempPath, if (isPartialResume) "ab" else "wb") ?: run {
                fileError = IllegalStateException(runBlocking { getString(Res.string.downloads_error_open_partial_file_failed) })
                null
            }

            reportProgress(startingBytesForResponse, totalBytesForResponse)
        }

        completionHandler(1L)
    }

    override fun URLSession(
        session: NSURLSession,
        dataTask: NSURLSessionDataTask,
        didReceiveData: NSData,
    ) {
        val statusCode = result?.statusCode ?: return
        if (statusCode !in 200..299 || fileError != null) return

        val file = outputFile ?: run {
            fileError = IllegalStateException(runBlocking { getString(Res.string.downloads_error_partial_file_not_open) })
            return
        }

        val bytesToWrite = didReceiveData.length.toLong()
        val wrote = fwrite(
            didReceiveData.bytes,
            1.convert(),
            bytesToWrite.convert(),
            file,
        ).toLong()
        if (wrote != bytesToWrite) {
            fileError = IllegalStateException(runBlocking { getString(Res.string.downloads_error_write_partial_file_failed) })
            return
        }
        fflush(file)

        bytesWrittenForResponse += bytesToWrite
        reportProgress(
            downloadedBytes = startingBytesForResponse + bytesWrittenForResponse,
            totalBytes = totalBytesForResponse,
        )
    }

    override fun URLSession(
        session: NSURLSession,
        task: NSURLSessionTask,
        didCompleteWithError: NSError?,
    ) {
        closeOutputFile()

        if (didCompleteWithError != null) {
            completion.completeExceptionally(
                IllegalStateException(didCompleteWithError.localizedDescription),
            )
            return
        }

        val error = fileError
        if (error != null) {
            completion.completeExceptionally(error)
            return
        }

        val response = result ?: task.response.toDownloadResult()
        if (attemptedRangeRequest && response.statusCode == 206) {
            val expectedSize = parseContentRangeTotal(response.contentRange)
            if (expectedSize == null || fileSizeOrNull(tempPath) != expectedSize) {
                completion.completeExceptionally(
                    IllegalStateException(runBlocking { getString(Res.string.downloads_error_finalize_file_failed) }),
                )
                return
            }
        }

        completion.complete(response)
    }

    override fun URLSessionDidFinishEventsForBackgroundURLSession(session: NSURLSession) {
        val identifier = session.configuration.identifier ?: return
        backgroundSessionCompletionHandlers.remove(identifier)?.invoke()
    }

    private fun closeOutputFile() {
        outputFile?.let { file ->
            fflush(file)
            fclose(file)
        }
        outputFile = null
    }

    private fun reportProgress(
        downloadedBytes: Long,
        totalBytes: Long?,
    ) {
        val normalizedDownloadedBytes = downloadedBytes.coerceAtLeast(0L)
        val nowMs = preciseNowMs()
        val reachedEnd = totalBytes != null && normalizedDownloadedBytes >= totalBytes

        if (!reachedEnd && !progressReports.isDue(nowMs)) return

        progressReports.restart(nowMs)
        onProgress(normalizedDownloadedBytes, totalBytes)
    }
}

private fun NSURLResponse?.toDownloadResult(): IosDownloadResult {
    val httpResponse = this as? NSHTTPURLResponse
    return IosDownloadResult(
        statusCode = httpResponse?.statusCode?.toInt() ?: 200,
        contentRange = httpResponse?.valueForHTTPHeaderField("Content-Range"),
        contentLength = httpResponse
            ?.valueForHTTPHeaderField("Content-Length")
            ?.toLongOrNull()
            ?.takeIf { it > 0L },
    )
}

@OptIn(ExperimentalForeignApi::class)
internal fun downloadsDirectoryPath(): String {
    val root = NSHomeDirectory().trimEnd('/')
    val path = "$root/Documents/nuvio_downloads"
    NSFileManager.defaultManager.createDirectoryAtPath(
        path = path,
        withIntermediateDirectories = true,
        attributes = null,
        error = null,
    )
    excludeFromBackupOnce(path)
    return path
}

private var downloadsExcludedFromBackup = false

/**
 * Downloads can be many GB and can be downloaded again, so they must not be part of iCloud or
 * computer backups. The flag is set on the folder and covers everything inside it, files that
 * were downloaded before this change included.
 */
@OptIn(ExperimentalForeignApi::class)
private fun excludeFromBackupOnce(path: String) {
    if (downloadsExcludedFromBackup) return
    val excluded = NSURL.fileURLWithPath(path)
        .setResourceValue(true, forKey = NSURLIsExcludedFromBackupKey, error = null)
    if (excluded) downloadsExcludedFromBackup = true
}

@OptIn(ExperimentalForeignApi::class)
internal fun removePathIfExists(path: String): Boolean {
    if (!NSFileManager.defaultManager.fileExistsAtPath(path)) return true
    return NSFileManager.defaultManager.removeItemAtPath(path, null)
}

@OptIn(ExperimentalForeignApi::class)
private suspend fun downloadToDestination(
    request: DownloadPlatformRequest,
    tempPath: String,
    destinationPath: String,
    handle: IosDownloadsTaskHandle,
    onProgress: (downloadedBytes: Long, totalBytes: Long?) -> Unit,
): Long? {
    var resumeFromBytes = fileSizeOrNull(tempPath)?.coerceAtLeast(0L) ?: 0L

    var attemptedRangeRequest = resumeFromBytes > 0L
    var result = performDownloadRequest(
        request = request,
        rangeStart = if (attemptedRangeRequest) resumeFromBytes else null,
        resumeFromBytes = resumeFromBytes,
        tempPath = tempPath,
        handle = handle,
        onProgress = onProgress,
    )

    if (attemptedRangeRequest && result.statusCode == 416) {
        removePathIfExists(tempPath)
        resumeFromBytes = 0L
        attemptedRangeRequest = false
        result = performDownloadRequest(
            request = request,
            rangeStart = null,
            resumeFromBytes = 0L,
            tempPath = tempPath,
            handle = handle,
            onProgress = onProgress,
        )
    }

    if (result.statusCode !in 200..299) {
        error(runBlocking { getString(Res.string.network_request_failed_http, result.statusCode) })
    }

    val isPartialResume = attemptedRangeRequest && result.statusCode == 206 && resumeFromBytes > 0L
    val startingBytes = if (isPartialResume) resumeFromBytes else 0L
    val totalBytes = resolveTotalBytes(
        startingBytes = startingBytes,
        isPartialResume = isPartialResume,
        contentRangeHeader = result.contentRange,
        contentLength = result.contentLength,
    )

    removePathIfExists(destinationPath)
    val moved = NSFileManager.defaultManager.moveItemAtPath(
        srcPath = tempPath,
        toPath = destinationPath,
        error = null,
    )
    if (!moved) {
        error(runBlocking { getString(Res.string.downloads_error_finalize_file_failed) })
    }
    return totalBytes
}

@OptIn(ExperimentalForeignApi::class)
private suspend fun performDownloadRequest(
    request: DownloadPlatformRequest,
    rangeStart: Long?,
    resumeFromBytes: Long,
    tempPath: String,
    handle: IosDownloadsTaskHandle,
    onProgress: (downloadedBytes: Long, totalBytes: Long?) -> Unit,
): IosDownloadResult {
    val url = NSURL(string = request.sourceUrl)
    val requestTimeoutSeconds = if (request.item.torrentSource != null) {
        TORRENT_DOWNLOAD_REQUEST_TIMEOUT_SECONDS
    } else {
        DOWNLOAD_REQUEST_TIMEOUT_SECONDS
    }
    val nativeRequest = NSMutableURLRequest(
        uRL = url,
        cachePolicy = NSURLRequestReloadIgnoringLocalCacheData,
        timeoutInterval = requestTimeoutSeconds,
    )
    nativeRequest.setHTTPMethod("GET")
    nativeRequest.setAllowsCellularAccess(true)
    nativeRequest.setAllowsExpensiveNetworkAccess(true)
    nativeRequest.setAllowsConstrainedNetworkAccess(true)
    request.sourceHeaders.forEach { (key, value) ->
        nativeRequest.setValue(value, forHTTPHeaderField = key)
    }
    if (rangeStart != null && rangeStart > 0L) {
        nativeRequest.setValue("bytes=$rangeStart-", forHTTPHeaderField = "Range")
    }

    val delegate = IosDownloadDelegate(
        attemptedRangeRequest = rangeStart != null && rangeStart > 0L,
        resumeFromBytes = resumeFromBytes,
        tempPath = tempPath,
        onProgress = onProgress,
    )
    val configuration = NSURLSessionConfiguration.defaultSessionConfiguration().apply {
        timeoutIntervalForRequest = requestTimeoutSeconds
        timeoutIntervalForResource = DOWNLOAD_RESOURCE_TIMEOUT_SECONDS
        waitsForConnectivity = true
        allowsCellularAccess = true
        allowsExpensiveNetworkAccess = true
        allowsConstrainedNetworkAccess = true
    }
    val session = NSURLSession.sessionWithConfiguration(
        configuration = configuration,
        delegate = delegate,
        delegateQueue = NSOperationQueue().apply {
            maxConcurrentOperationCount = 1
        },
    )
    val task = session.dataTaskWithRequest(nativeRequest)

    handle.attach(task, session)
    onProgress(resumeFromBytes.coerceAtLeast(0L), null)
    task.resume()

    return try {
        delegate.awaitCompletion()
    } finally {
        session.finishTasksAndInvalidate()
    }
}

@OptIn(ExperimentalForeignApi::class)
internal fun fileSizeOrNull(path: String): Long? {
    val attrs = NSFileManager.defaultManager.attributesOfItemAtPath(path, error = null)
    val value = attrs?.get("NSFileSize")
    return when (value) {
        is Long -> value
        is Number -> value.toLong()
        else -> null
    }
}

/** Every download on the device is under the app's downloads folder; anything else is on a drive. */
private fun isDrivePath(path: String): Boolean = "/Documents/nuvio_downloads/" !in path

private fun String.toLocalPath(): String? {
    val value = trim()
    if (value.startsWith("file:")) {
        return NSURL(string = value).path ?: value.removePrefix("file://")
    }
    return value.takeIf { it.isNotBlank() }
}

private fun resolveTotalBytes(
    startingBytes: Long,
    isPartialResume: Boolean,
    contentRangeHeader: String?,
    contentLength: Long?,
): Long? {
    parseContentRangeTotal(contentRangeHeader)?.let { return it }
    val normalizedLength = contentLength?.takeIf { it > 0L } ?: return null
    return if (isPartialResume && startingBytes > 0L) {
        startingBytes + normalizedLength
    } else {
        normalizedLength
    }
}

private fun parseContentRangeTotal(headerValue: String?): Long? {
    val value = headerValue?.trim().orEmpty()
    if (value.isBlank()) return null
    val slashIndex = value.lastIndexOf('/')
    if (slashIndex == -1 || slashIndex == value.lastIndex) return null
    val totalPart = value.substring(slashIndex + 1).trim()
    if (totalPart == "*") return null
    return totalPart.toLongOrNull()?.takeIf { it > 0L }
}


/** Called when the person stops the transfer from the system's progress display. */
fun cancelStorageMoveFromSystem() {
    DownloadsRepository.cancelStorageMove()
}

/** Room for a file the person asked for, counting what iOS frees up on demand, as Settings does. */
@OptIn(ExperimentalForeignApi::class)
internal fun deviceFreeBytes(path: String): Long {
    val key = NSURLVolumeAvailableCapacityForImportantUsageKey
    val important = (NSURL.fileURLWithPath(path).resourceValuesForKeys(listOf(key), null)?.get(key) as? Number)?.toLong()
    return important?.takeIf { it > 0L } ?: fileSystemSpace(path).first
}
