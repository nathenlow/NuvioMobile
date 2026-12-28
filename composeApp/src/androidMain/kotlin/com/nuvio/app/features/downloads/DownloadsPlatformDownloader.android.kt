package com.nuvio.app.features.downloads

import java.io.FileOutputStream
import android.os.ParcelFileDescriptor
import android.net.Uri
import android.content.Context
import android.content.Intent
import android.os.Build
import androidx.core.content.FileProvider
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.takeWhile
import java.io.File
import java.net.URI

internal actual object DownloadsPlatformDownloader {
    private var appContext: Context? = null
    private var downloadScheduler: AndroidDownloadScheduler? = null
    private val observerScope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

    fun initialize(context: Context) {
        scheduler(context)
        DownloadsDrive.initialize(context)
    }

    /** Android starts downloads only while the app is on screen, so those it refused before start now. */
    fun onAppVisible() {
        downloadScheduler?.pump()
    }

    actual fun onStorageMoveStarted() {
        appContext?.let(DownloadsMoveWorker::start)
    }

    actual fun onStorageMoveFinished(message: String) {
        DownloadsLiveStatusPlatform.notifyMoveFinished(message)
    }

    @Synchronized
    internal fun scheduler(context: Context): AndroidDownloadScheduler {
        appContext = context.applicationContext
        DownloadsDrive.initialize(context)
        return downloadScheduler ?: AndroidDownloadScheduler(context.applicationContext).also { downloadScheduler = it }
    }

    actual fun fileNamesInTransfer(): Set<String> =
        downloadScheduler?.store?.transfers?.value?.values.orEmpty()
            .filter { it.item.status != DownloadStatus.Completed }
            .mapTo(hashSetOf()) { it.item.fileName }

    internal fun managedTransfers(): List<AndroidDownloadTransfer> =
        downloadScheduler?.store?.transfers?.value?.values?.toList().orEmpty()

    actual fun restoreItem(item: DownloadItem): DownloadItem = downloadScheduler?.restore(item)
        ?: if (item.status == DownloadStatus.Downloading) item.copy(status = DownloadStatus.Paused) else item

    actual fun start(
        request: DownloadPlatformRequest,
        onProgress: (downloadedBytes: Long, totalBytes: Long?) -> Unit,
        onSuccess: (localFileUri: String, totalBytes: Long?) -> Unit,
        onFailure: (message: String) -> Unit,
        onPaused: () -> Unit,
    ): DownloadsTaskHandle {
        val scheduler = checkNotNull(downloadScheduler) { "Downloads are not initialized" }
        val transfer = scheduler.enqueue(request.item)
        val observer = observerScope.launch {
            scheduler.store.transfers.map { it[request.destinationFileName] }
                .distinctUntilChanged()
                .takeWhile { current ->
                    if (current == null || current.generation != transfer.generation) return@takeWhile false
                    val item = current.item
                    when (item.status) {
                        DownloadStatus.Downloading -> onProgress(item.downloadedBytes, item.totalBytes)
                        DownloadStatus.Completed -> onSuccess(checkNotNull(item.localFileUri), item.totalBytes)
                        DownloadStatus.Failed -> onFailure(item.errorMessage ?: "Download failed")
                        DownloadStatus.Paused -> onPaused()
                    }
                    item.status == DownloadStatus.Downloading
                }.collect()
        }
        return object : DownloadsTaskHandle {
            override fun cancel() {
                observer.cancel()
                if (scheduler.store.get(request.destinationFileName)?.generation == transfer.generation) {
                    scheduler.pause(request.destinationFileName)
                }
            }
        }
    }

    actual fun removeFile(localFileUri: String?): Boolean {
        if (localFileUri.isNullOrBlank()) return false
        appContext?.let { context ->
            DownloadsDrive.parseVideoUri(context, localFileUri)?.let { (driveId, fileName) ->
                return DownloadsDrive.delete(context, driveId, fileName)
            }
        }
        val file = localFileUri.toLocalFileOrNull() ?: return false
        return runCatching { file.delete() }.getOrDefault(false)
    }

    actual val writesToDrive: Boolean = true

    actual val managesQueue: Boolean = true

    actual fun isQueued(fileName: String): Boolean = downloadScheduler?.isQueued(fileName) == true

    actual fun reprioritize(fileNames: List<String>) {
        downloadScheduler?.reprioritize(fileNames)
    }

    actual fun listDownloadEntries(): List<String> {
        val context = appContext ?: return emptyList()
        return AndroidDownloadStorage.volumes(context)
            .flatMap { it.directory.list()?.toList().orEmpty() }
            .filterNot { it.endsWith(MOVING_SUFFIX) }
            .distinct()
    }

    actual fun storageVolumes(): List<DownloadStorageVolume> {
        val context = appContext ?: return emptyList()
        val drives = DownloadsDrive.state.value.drives
        // An SD card with an allowed folder is listed once, unless downloads are still in the app's folder on it.
        // The one new downloads go to is always listed.
        val setting = DownloadsStorage.loadStorageVolumeId()
        val folders = AndroidDownloadStorage.volumes(context).filterNot { volume ->
            volume.id != setting && drives.any { volume.id == "volume:" + driveUuid(it.id) } && volume.directory.list().isNullOrEmpty()
        }
        return drives + folders.map {
            DownloadStorageVolume(
                id = it.id,
                label = it.label,
                removable = it.removable,
                freeBytes = it.freeBytes,
                totalBytes = it.totalBytes,
            )
        }
    }

    actual fun selectedStorageVolumeId(): String {
        val context = appContext ?: return AndroidDownloadStorage.INTERNAL_ID
        // A chosen drive stays chosen while it is unplugged; downloads for it wait.
        DownloadsStorage.loadStorageVolumeId()?.takeIf(::isDriveVolumeId)?.let { return it }
        return AndroidDownloadStorage.currentVolume(context).id
    }

    actual fun selectStorageVolume(volumeId: String) {
        DownloadsStorage.saveStorageVolumeId(volumeId)
    }

    actual fun storageVolumeIdOf(item: DownloadItem): String? {
        val context = appContext ?: return null
        item.driveId?.let { return it }
        item.localFileUri?.toLocalFileOrNull()?.takeIf { it.exists() }?.let {
            return AndroidDownloadStorage.volumeIdOf(context, it)
        }
        return AndroidDownloadStorage.volumes(context).firstOrNull { volume ->
            File(volume.directory, item.fileName).exists() || File(volume.directory, "${item.fileName}.part").exists()
        }?.id
    }

    actual fun boundStorageIdOf(item: DownloadItem): String =
        item.driveId ?: downloadScheduler?.volumeIdOf(item) ?: AndroidDownloadStorage.INTERNAL_ID

    actual fun isStorageConnected(item: DownloadItem): Boolean =
        item.driveId?.let(::isDriveConnected) ?: (downloadScheduler?.volumeOf(item) != null)

    actual fun isOnDisconnectedStorage(localFileUri: String?): Boolean {
        val context = appContext ?: return false
        DownloadsDrive.parseVideoUri(context, localFileUri)?.let { (driveId, _) -> return !isDriveConnected(driveId) }
        val file = localFileUri?.toLocalFileOrNull() ?: return false
        return AndroidDownloadStorage.isOnDisconnectedStorage(context, file)
    }

    actual suspend fun moveToVolume(item: DownloadItem, volumeId: String, onBytes: (Long) -> Unit): DownloadItem =
        withContext(Dispatchers.IO) {
            val context = checkNotNull(appContext) { "Downloads are not initialized" }
            if (isDriveVolumeId(volumeId)) return@withContext moveToDrive(context, item, volumeId, onBytes)
            if (item.driveId != null) return@withContext moveFromDrive(context, item, volumeId, onBytes)
            val target = AndroidDownloadStorage.volumes(context).firstOrNull { it.id == volumeId }
                ?: error("That storage is not connected")
            check(target.directory.isDirectory || target.directory.mkdirs()) { "Cannot create the downloads folder" }
            val video = item.localFileUri?.toLocalFileOrNull()?.takeIf { it.exists() }
            val sourceDir = video?.parentFile ?: downloadScheduler?.volumeOf(item)?.directory
                ?: error("That storage is not connected")
            if (sourceDir.canonicalPath == target.directory.canonicalPath) return@withContext item
            moveDownloadFiles(item.fileName, sourceDir, target.directory, onBytes)
            downloadScheduler?.onMoved(item, volumeId)
            val moved = File(target.directory, item.fileName)
            if (item.status == DownloadStatus.Completed && moved.exists()) {
                item.copy(localFileUri = moved.toURI().toString())
            } else {
                item
            }
        }


    private fun isDriveConnected(driveId: String): Boolean =
        DownloadsDrive.state.value.drives.any { it.id == driveId }

    /** Copies a finished download to a drive; the device's copy goes only once the drive has it all. */
    private suspend fun moveToDrive(
        context: Context,
        item: DownloadItem,
        driveId: String,
        onBytes: (Long) -> Unit,
    ): DownloadItem {
        check(Build.VERSION.SDK_INT >= 26)
        val video = item.localFileUri?.toLocalFileOrNull()?.takeIf { it.exists() } ?: return item
        val root = DownloadsDrive.root(context, driveId) ?: error("That storage is not connected")
        DriveFiles.bind(context)
        val job = currentCoroutineContext()
        try {
            DriveDownloadTarget(context, root, item.fileName).copyFrom(video, onBytes) { job.ensureActive() }
        } catch (error: Throwable) {
            runCatching { DownloadsDrive.deletePartial(context, item.fileName) }
            throw error
        }
        val shadow = File(DownloadsDrive.shadowDirectory(context, root.uuid).apply { mkdirs() }, item.fileName)
        listOf(".subtitles", ".artwork").forEach { suffix ->
            File(video.path + suffix).takeIf { it.isDirectory }?.copyRecursively(File(shadow.path + suffix), overwrite = true)
        }
        val moved = item.copy(
            driveId = driveId,
            localFileUri = DownloadsDrive.videoUri(context, root.uuid, item.fileName).toString(),
        )
        DownloadsDrive.publishCompleted(context, root, moved)
        video.delete()
        listOf(".subtitles", ".artwork").forEach { File(video.path + it).deleteRecursively() }
        DownloadsDrive.refresh()
        return moved
    }

    /** Copies a drive video to the device. The drive's copy is deleted once the device's one is listed. */
    private suspend fun moveFromDrive(
        context: Context,
        item: DownloadItem,
        volumeId: String,
        onBytes: (Long) -> Unit,
    ): DownloadItem {
        check(Build.VERSION.SDK_INT >= 26)
        val (driveId, fileName) = DownloadsDrive.parseVideoUri(context, item.localFileUri) ?: return item
        val target = AndroidDownloadStorage.volumes(context).firstOrNull { it.id == volumeId }
            ?: error("That storage is not connected")
        check(target.directory.isDirectory || target.directory.mkdirs()) { "Cannot create the downloads folder" }
        DriveFiles.bind(context)
        val source = DownloadsDrive.documentFor(context, Uri.parse(item.localFileUri))
            ?: error("That storage is not connected")
        val video = File(target.directory, fileName)
        val partial = File(target.directory, "$fileName.part")
        val job = currentCoroutineContext()
        try {
            ParcelFileDescriptor.AutoCloseInputStream(DriveFiles.open(source, "r")).use { input ->
                FileOutputStream(partial).use { output ->
                    val buffer = ByteArray(256 * 1024)
                    while (true) {
                        job.ensureActive()
                        val read = input.read(buffer)
                        if (read < 0) break
                        output.write(buffer, 0, read)
                        onBytes(read.toLong())
                    }
                    output.fd.sync()
                }
            }
            // A drive pulled mid-way can end the read early without an error.
            check(partial.length() == item.sizeOnDiskBytes && partial.renameTo(video)) { "The copy is incomplete" }
        } finally {
            partial.delete()
        }
        val shadow = File(DownloadsDrive.shadowDirectory(context, driveUuid(driveId)), fileName)
        listOf(".subtitles", ".artwork").forEach { suffix ->
            File(shadow.path + suffix).takeIf { it.isDirectory }?.copyRecursively(File(video.path + suffix), overwrite = true)
        }
        return item.copy(driveId = null, fileName = fileName, localFileUri = video.toURI().toString())
    }

    actual fun removePartialFile(destinationFileName: String): Boolean {
        val scheduler = downloadScheduler ?: return false
        scheduler.remove(destinationFileName)
        return true
    }

    actual fun resolveLocalFileUri(localFileUri: String?, destinationFileName: String): String? {
        // A drive video is there exactly when its drive is; a device file of the same name is not it.
        appContext?.let { context ->
            DownloadsDrive.parseVideoUri(context, localFileUri)?.let { (driveId, _) ->
                return localFileUri?.takeIf { isDriveConnected(driveId) }
            }
        }
        localFileUri
            ?.toLocalFileOrNull()
            ?.takeIf { it.exists() }
            ?.let { return it.toURI().toString() }

        val context = appContext ?: return null
        val fileName = destinationFileName.trim().takeIf { it.isNotBlank() }
            ?: localFileUri
                ?.toLocalFileOrNull()
                ?.name
                ?.takeIf { it.isNotBlank() }
            ?: return null
        // The file may be on any storage the downloads were kept on.
        return AndroidDownloadStorage.volumes(context)
            .map { File(it.directory, fileName) }
            .firstOrNull { it.exists() }
            ?.toURI()?.toString()
    }

    actual fun openDownloadsDirectory(): Boolean {
        val context = appContext ?: return false
        val downloadsDir = AndroidDownloadStorage.currentVolume(context).directory.apply { mkdirs() }
        val uri = runCatching {
            FileProvider.getUriForFile(
                context,
                "${context.packageName}.fileprovider",
                downloadsDir,
            )
        }.getOrNull() ?: return false

        val intents = listOf(
            Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(uri, "resource/folder")
            },
            Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(uri, "vnd.android.document/directory")
            },
            Intent(Intent.ACTION_VIEW).apply {
                data = uri
            },
        )

        return intents.any { intent ->
            intent.addCategory(Intent.CATEGORY_DEFAULT)
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            intent.addFlags(Intent.FLAG_GRANT_PREFIX_URI_PERMISSION)

            runCatching {
                context.startActivity(intent)
                true
            }.getOrDefault(false)
        }
    }
}

private fun String.toLocalFileOrNull(): File? {
    return runCatching {
        if (startsWith("file:")) {
            File(URI(this))
        } else {
            File(this)
        }
    }.getOrNull()
}

/**
 * Moves one file or folder. On the same disk it is renamed; between disks it is copied to a temporary
 * name and renamed, and the original is removed only after the copy is complete.
 */
/**
 * Moves one download's files from [sourceDir] to [targetDir]: the video or partial file, and the side
 * folders (subtitles, pictures, record) next to it. Set [tryRename] to false to force the copy path
 * used between two disks.
 */
internal suspend fun moveDownloadFiles(
    fileName: String,
    sourceDir: File,
    targetDir: File,
    onBytes: (Long) -> Unit,
    tryRename: Boolean = true,
) {
    listOf(fileName, "$fileName.part", "$fileName.subtitles", "$fileName.artwork").forEach { name ->
        val source = File(sourceDir, name)
        if (source.exists()) moveEntry(source, File(targetDir, name), onBytes, tryRename)
    }
}

private suspend fun moveEntry(source: File, destination: File, onBytes: (Long) -> Unit, tryRename: Boolean = true) {
    if (source.isDirectory) {
        check(destination.isDirectory || destination.mkdirs()) { "Cannot create ${destination.name}" }
        source.listFiles().orEmpty().forEach { moveEntry(it, File(destination, it.name), onBytes, tryRename) }
        source.delete()
        return
    }
    val size = source.length()
    if (tryRename && source.renameTo(destination)) {
        onBytes(size)
        return
    }
    val temporary = File(destination.parentFile, destination.name + MOVING_SUFFIX)
    try {
        source.inputStream().use { input ->
            temporary.outputStream().use { output ->
                val buffer = ByteArray(256 * 1024)
                while (true) {
                    currentCoroutineContext().ensureActive()
                    val read = input.read(buffer)
                    if (read < 0) break
                    output.write(buffer, 0, read)
                    onBytes(read.toLong())
                }
                output.fd.sync()
            }
        }
        if (!temporary.renameTo(destination)) throw java.io.IOException("Could not finish moving ${source.name}")
        source.delete()
    } catch (error: Throwable) {
        temporary.delete()
        throw error
    }
}
