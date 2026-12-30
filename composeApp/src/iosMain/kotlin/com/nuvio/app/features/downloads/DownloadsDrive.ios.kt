package com.nuvio.app.features.downloads

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.uikit.LocalUIViewController
import kotlin.concurrent.Volatile
import kotlinx.cinterop.BooleanVar
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.alloc
import kotlinx.cinterop.convert
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.ptr
import kotlinx.cinterop.usePinned
import kotlinx.cinterop.value
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import platform.Foundation.NSData
import platform.Foundation.NSFileManager
import platform.Foundation.NSURL
import platform.Foundation.NSURLVolumeNameKey
import platform.Foundation.NSUUID
import platform.Foundation.NSUserDefaults
import platform.Foundation.base64EncodedStringWithOptions
import platform.Foundation.create
import platform.Foundation.dataWithContentsOfFile
import platform.Foundation.writeToFile
import platform.UIKit.UIDocumentPickerDelegateProtocol
import platform.UIKit.UIDocumentPickerViewController
import platform.UIKit.UIViewController
import platform.UniformTypeIdentifiers.UTTypeFolder
import platform.darwin.NSObject
import platform.posix.fclose
import platform.posix.fflush
import platform.posix.fileno
import platform.posix.fopen
import platform.posix.fread
import platform.posix.fsync
import platform.posix.fwrite
import platform.posix.memcpy

private const val FOLDERS_KEY = "nuvio_drive_folders"
private const val RECORD_SUFFIX = ".nuvio.json"
private const val POLL_MS = 3_000L
private val SIDE_FOLDERS = listOf(".subtitles", ".artwork")

/** A chosen folder that can be read right now. */
internal data class IosDriveRoot(val uuid: String, val path: String, val label: String)

/**
 * Drives on iOS. The system does not say when one is plugged in or pulled, so the chosen folders are
 * looked at when the app comes to the front and every few seconds while it is open.
 */
@OptIn(ExperimentalForeignApi::class)
internal actual object DownloadsDrive {
    actual val supported: Boolean = true
    actual val detectsDrives: Boolean = false

    private val _state = MutableStateFlow(DriveState())
    actual val state: StateFlow<DriveState> = _state

    // One thread at a time touches the folders and what is remembered about them.
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default.limitedParallelism(1))
    private val opened = mutableMapOf<String, NSURL>()
    private var seen = ""
    private var watching = false

    @Volatile
    private var roots: List<IosDriveRoot> = emptyList()

    actual fun refresh() {
        scope.launch {
            load(force = true)
            if (watching) return@launch
            watching = true
            scope.launch {
                while (true) {
                    delay(POLL_MS)
                    if (saved().isNotEmpty()) load(force = false)
                }
            }
        }
    }

    actual fun dismissUnapproved() = Unit

    fun root(driveId: String): IosDriveRoot? = roots.firstOrNull { driveVolumeId(it.uuid) == driveId }

    fun rootOf(path: String): IosDriveRoot? = roots.firstOrNull { path.startsWith(it.path + "/") }

    /** Remembers the folder the user picked. A "Nuvio" folder inside it is used when there is one. */
    fun allow(url: NSURL) {
        scope.launch {
            val accessed = url.startAccessingSecurityScopedResource()
            val bookmark = url.bookmarkDataWithOptions(0u, null, null, null)
            if (accessed) url.stopAccessingSecurityScopedResource()
            if (bookmark == null) return@launch
            // Picking the same folder again keeps its id, which the setting and waiting downloads go by.
            val folders = saved()
            val known = folders.firstOrNull { (_, data) -> resolve(data)?.path == url.path }?.first
            val others = folders.filterNot { (uuid, _) -> uuid == known }
            save(others + ((known ?: NSUUID().UUIDString) to bookmark.base64EncodedStringWithOptions(0u)))
            load(force = true)
        }
    }

    /** Deletes a finished video and everything saved with it. False when the video is still there. */
    fun delete(path: String): Boolean {
        if (rootOf(path) == null) return false
        // The video goes first: without it the record lists nothing, while a video without a record would
        // take up room that nobody can see.
        val files = NSFileManager.defaultManager
        if (files.fileExistsAtPath(path) && !files.removeItemAtPath(path, null)) return false
        (listOf(RECORD_SUFFIX, ".part") + SIDE_FOLDERS).forEach { suffix ->
            if (files.fileExistsAtPath(path + suffix)) files.removeItemAtPath(path + suffix, null)
        }
        _state.update { current ->
            current.copy(items = current.items.filterNot { it.localFileUri?.let(::filePath) == path })
        }
        return true
    }

    /** Copies the finished video's side folders into the drive, and then its record, which lists it. */
    fun publish(item: DownloadItem, localVideoPath: String, root: IosDriveRoot) {
        val target = "${root.path}/${item.fileName}"
        SIDE_FOLDERS.forEach { suffix -> copySideFolder(localVideoPath + suffix, target + suffix) }
        check(writeBytes(target + RECORD_SUFFIX, encodeDriveRecord(item).encodeToByteArray())) {
            "Could not write to the drive"
        }
    }

    private fun saved(): List<Pair<String, String>> =
        NSUserDefaults.standardUserDefaults.stringArrayForKey(FOLDERS_KEY).orEmpty()
            .filterIsInstance<String>()
            .mapNotNull { entry -> entry.split('|', limit = 2).takeIf { it.size == 2 }?.let { it[0] to it[1] } }

    private fun save(folders: List<Pair<String, String>>) {
        NSUserDefaults.standardUserDefaults.setObject(folders.map { "${it.first}|${it.second}" }, forKey = FOLDERS_KEY)
    }

    private fun resolve(base64: String): NSURL? = memScoped {
        val data = NSData.create(base64EncodedString = base64, options = 0u) ?: return null
        val stale = alloc<BooleanVar>()
        NSURL.URLByResolvingBookmarkData(data, 0u, null, stale.ptr, null)
    }

    private fun entries(path: String): List<String>? =
        NSFileManager.defaultManager.contentsOfDirectoryAtPath(path, null)?.filterIsInstance<String>()

    private fun load(force: Boolean) {
        val connected = saved().mapNotNull { (uuid, data) ->
            var url = opened[uuid]
            if (url == null || url.path?.let(::entries) == null) {
                url?.stopAccessingSecurityScopedResource()
                opened.remove(uuid)
                url = resolve(data) ?: return@mapNotNull null
                url.startAccessingSecurityScopedResource()
                opened[uuid] = url
            }
            val top = url.path ?: return@mapNotNull null
            val names = entries(top) ?: return@mapNotNull null
            val path = if ("Nuvio" in names) "$top/Nuvio" else top
            val label = url.resourceValuesForKeys(listOf(NSURLVolumeNameKey), null)
                ?.get(NSURLVolumeNameKey) as? String
            IosDriveRoot(uuid, path, label ?: url.lastPathComponent.orEmpty())
        }
        roots = connected
        val listing = connected.map { root -> root to entries(root.path).orEmpty().sorted() }
        val signature = listing.joinToString { (root, names) -> "${root.path}:$names" }
        if (!force && signature == seen) return
        seen = signature
        _state.value = DriveState(
            drives = connected.map { root ->
                val (free, total) = fileSystemSpace(root.path)
                DownloadStorageVolume(driveVolumeId(root.uuid), root.label, true, free, total)
            },
            items = listing.flatMap { (root, names) -> scan(root, names.toSet()) },
        )
    }

    actual fun updateSpace() {
        _state.update { current ->
            current.copy(
                drives = current.drives.map { drive ->
                    val root = roots.firstOrNull { driveVolumeId(it.uuid) == drive.id } ?: return@map drive
                    val (free, total) = fileSystemSpace(root.path)
                    drive.copy(freeBytes = free, totalBytes = total)
                },
            )
        }
    }

    private fun scan(root: IosDriveRoot, names: Set<String>): List<DownloadItem> =
        names.filter { it.endsWith(RECORD_SUFFIX) && !it.startsWith(".") }.mapNotNull { recordName ->
            val fileName = recordName.removeSuffix(RECORD_SUFFIX)
            if (fileName !in names) return@mapNotNull null
            val record = readBytes("${root.path}/$recordName")?.let { decodeDriveRecord(it.decodeToString()) }
                ?: return@mapNotNull null
            val video = "${root.path}/$fileName"
            val size = fileSizeOrNull(video) ?: return@mapNotNull null
            record.copy(
                driveId = driveVolumeId(root.uuid),
                fileName = fileName,
                localFileUri = NSURL.fileURLWithPath(video).absoluteString,
                status = DownloadStatus.Completed,
                downloadedBytes = size,
                totalBytes = size,
                errorMessage = null,
                waitingForDrive = false,
                moveToDriveId = null,
            )
        }
}

/** Free and total bytes of the storage holding [path]; zeros when it does not say. */
@OptIn(ExperimentalForeignApi::class)
internal fun fileSystemSpace(path: String): Pair<Long, Long> {
    val attributes = NSFileManager.defaultManager.attributesOfFileSystemForPath(path, null)
    fun read(key: String) = (attributes?.get(key) as? Number)?.toLong() ?: 0L
    return read("NSFileSystemFreeSize") to read("NSFileSystemSize")
}

internal fun filePath(uri: String): String? = NSURL(string = uri).path

@OptIn(ExperimentalForeignApi::class)
private fun readBytes(path: String): ByteArray? {
    val data = NSData.dataWithContentsOfFile(path) ?: return null
    val bytes = ByteArray(data.length.toInt())
    if (bytes.isNotEmpty()) bytes.usePinned { memcpy(it.addressOf(0), data.bytes, data.length) }
    return bytes
}

@OptIn(ExperimentalForeignApi::class)
private fun writeBytes(path: String, bytes: ByteArray): Boolean {
    if (bytes.isEmpty()) return NSFileManager.defaultManager.createFileAtPath(path, null, null)
    val data = bytes.usePinned { NSData.create(bytes = it.addressOf(0), length = bytes.size.convert()) }
    return data.writeToFile(path, true)
}

/** Copies the subtitles or pictures beside a video, leaving out anything holding an address. */
@OptIn(ExperimentalForeignApi::class)
internal fun copySideFolder(source: String, target: String) {
    val names = NSFileManager.defaultManager.contentsOfDirectoryAtPath(source, null)?.filterIsInstance<String>()
    if (names.isNullOrEmpty()) return
    NSFileManager.defaultManager.createDirectoryAtPath(target, true, null, null)
    names.forEach { name ->
        val bytes = readBytes("$source/$name") ?: return@forEach
        driveSideFile(name, bytes)?.let { check(writeBytes("$target/$name", it)) { "Could not copy $name" } }
    }
}

/**
 * Copies a video through a partial file, so [target] only ever holds the whole of it. A drive pulled
 * mid-way can end the read early without an error, so the length is checked.
 */
@OptIn(ExperimentalForeignApi::class)
internal fun copyVideo(source: String, target: String, onBytes: (Long) -> Unit, checkActive: () -> Unit) {
    val expected = fileSizeOrNull(source) ?: error("The video is not there")
    val partial = "$target.part"
    try {
        val input = fopen(source, "rb") ?: error("Could not read the video")
        var copied = 0L
        try {
            val output = fopen(partial, "wb") ?: error("Could not write the video")
            var closed = false
            try {
                val buffer = ByteArray(1 shl 20)
                buffer.usePinned { pinned ->
                    while (true) {
                        checkActive()
                        val read = fread(pinned.addressOf(0), 1.convert(), buffer.size.convert(), input).toInt()
                        if (read <= 0) break
                        check(fwrite(pinned.addressOf(0), 1.convert(), read.convert(), output).toInt() == read) {
                            "Could not write the video"
                        }
                        copied += read
                        onBytes(read.toLong())
                    }
                }
                // The original is deleted after this, so the copy has to be on the drive and not on its way there.
                check(fflush(output) == 0 && fsync(fileno(output)) == 0) { "Could not write the video" }
                closed = true
                check(fclose(output) == 0) { "Could not write the video" }
            } finally {
                if (!closed) fclose(output)
            }
        } finally {
            fclose(input)
        }
        check(copied == expected) { "The copy is incomplete" }
        NSFileManager.defaultManager.removeItemAtPath(target, null)
        check(NSFileManager.defaultManager.moveItemAtPath(partial, target, null)) { "Could not finish the copy" }
    } finally {
        NSFileManager.defaultManager.removeItemAtPath(partial, null)
    }
}

@Composable
internal actual fun rememberDriveFolderPicker(): () -> Unit {
    val presenter = LocalUIViewController.current
    val delegate = remember {
        object : NSObject(), UIDocumentPickerDelegateProtocol {
            override fun documentPicker(controller: UIDocumentPickerViewController, didPickDocumentsAtURLs: List<*>) {
                (didPickDocumentsAtURLs.firstOrNull() as? NSURL)?.let(DownloadsDrive::allow)
            }
        }
    }
    return {
        val picker = UIDocumentPickerViewController(forOpeningContentTypes = listOf(UTTypeFolder))
        picker.delegate = delegate
        picker.allowsMultipleSelection = false
        // The button may be inside a sheet, so present from whatever is on top.
        var top: UIViewController = presenter
        while (true) top = top.presentedViewController ?: break
        top.presentViewController(picker, true, null)
    }
}
