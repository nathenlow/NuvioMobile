package com.nuvio.app.features.downloads

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.ParcelFileDescriptor
import android.os.storage.StorageManager
import android.os.storage.StorageVolume
import android.provider.DocumentsContract
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.RequiresApi
import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.ContextCompat
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

private const val RECORD_SUFFIX = ".nuvio.json"
private const val EXTERNAL_STORAGE_AUTHORITY = "com.android.externalstorage.documents"
private val SIDE_FOLDERS = listOf(".subtitles", ".artwork")

/** A folder the user allowed on a connected drive. */
internal data class DriveRoot(val uuid: String, val label: String, val tree: Uri, val directory: File)

@android.annotation.SuppressLint("NewApi")
internal actual object DownloadsDrive {
    private var appContext: Context? = null
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val refreshLane = CoroutineScope(SupervisorJob() + Dispatchers.IO.limitedParallelism(1))
    private var scanJob: Job? = null
    // Free and total bytes by drive, as last measured.
    private val spaces = java.util.concurrent.ConcurrentHashMap<String, Pair<Long, Long>>()
    private val _state = MutableStateFlow(DriveState())

    actual val detectsDrives: Boolean = true
    actual val supported: Boolean get() = Build.VERSION.SDK_INT >= 26
    actual val state: StateFlow<DriveState> = _state.asStateFlow()

    @Synchronized
    fun initialize(context: Context) {
        if (!supported || appContext != null) return
        val app = context.applicationContext
        appContext = app
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context?, intent: Intent?) = refreshSoon()
        }
        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_MEDIA_MOUNTED)
            addAction(Intent.ACTION_MEDIA_UNMOUNTED)
            addAction(Intent.ACTION_MEDIA_EJECT)
            addAction(Intent.ACTION_MEDIA_REMOVED)
            addAction(Intent.ACTION_MEDIA_BAD_REMOVAL)
            addDataScheme("file")
        }
        ContextCompat.registerReceiver(app, receiver, filter, ContextCompat.RECEIVER_EXPORTED)
        if (Build.VERSION.SDK_INT >= 30) {
            app.getSystemService(StorageManager::class.java).registerStorageVolumeCallback(
                ContextCompat.getMainExecutor(app),
                object : StorageManager.StorageVolumeCallback() {
                    override fun onStateChanged(volume: StorageVolume) = refreshSoon()
                },
            )
        }
        refresh()
    }

    /** For news from the system, which comes on the main thread while the storage may be slow to answer. */
    private fun refreshSoon() {
        refreshLane.launch { refresh() }
    }

    private fun removableVolumes(context: Context): List<StorageVolume> =
        context.getSystemService(StorageManager::class.java).storageVolumes.filter {
            !it.isPrimary && it.isRemovable && it.uuid != null && it.state == Environment.MEDIA_MOUNTED
        }

    private fun directoryOf(volume: StorageVolume): File =
        (if (Build.VERSION.SDK_INT >= 30) volume.directory else null) ?: File("/storage/${volume.uuid}")

    /** The allowed folders of the drives that are connected now. */
    fun roots(context: Context): List<DriveRoot> {
        val grants = context.contentResolver.persistedUriPermissions
            .filter { it.isReadPermission && it.isWritePermission && it.uri.authority == EXTERNAL_STORAGE_AUTHORITY }
            .sortedByDescending { it.persistedTime }
        if (grants.isEmpty()) return emptyList()
        return removableVolumes(context).mapNotNull { volume ->
            val uuid = volume.uuid ?: return@mapNotNull null
            val grant = grants.firstOrNull {
                runCatching { DocumentsContract.getTreeDocumentId(it.uri).substringBefore(':') }.getOrNull() == uuid
            } ?: return@mapNotNull null
            DriveRoot(uuid, volume.getDescription(context), grant.uri, directoryOf(volume))
        }
    }

    fun root(context: Context, driveId: String): DriveRoot? =
        roots(context).firstOrNull { it.uuid == driveUuid(driveId) }

    actual fun refresh() {
        val context = appContext ?: return
        val roots = roots(context)
        // The helper process is only started for people who use a drive.
        if (roots.isNotEmpty()) DriveFiles.bind(context)
        val drives = roots.map {
            DownloadStorageVolume(
                id = driveVolumeId(it.uuid),
                label = it.label,
                removable = true,
                freeBytes = spaces[it.uuid]?.first ?: 0L,
                totalBytes = spaces[it.uuid]?.second ?: 0L,
            )
        }
        val allowed = roots.mapTo(hashSetOf()) { it.uuid }
        val dismissed = dismissedDrives(context).getStringSet("uuids", emptySet()).orEmpty()
        val unapproved = removableVolumes(context)
            .firstOrNull { it.uuid !in allowed && it.uuid !in dismissed }
            ?.getDescription(context)
        val cards = AndroidDownloadStorage.volumes(context).filter { it.removable }.mapTo(hashSetOf()) { it.id }
        // What left with a drive goes at once; what is on a new one follows when it has been read.
        _state.update { current ->
            DriveState(drives, unapproved, current.items.filter { item -> drives.any { it.id == item.driveId } }, cards)
        }
        synchronized(this) {
            scanJob?.cancel()
            scanJob = scope.launch {
                // The folder's path says nothing about a USB drive the app may not read directly (it
                // answers 0), so the space is read from an open file on the drive.
                applySpace(context, roots)
                ensureActive()
                val items = roots.flatMap { root ->
                    runCatching { scan(context, root) { ensureActive() } }.getOrDefault(emptyList())
                }
                ensureActive()
                _state.update { current -> current.copy(items = items) }
            }
        }
    }

    /** Call off the main thread: it waits for the helper process. */
    actual fun updateSpace() {
        val context = appContext ?: return
        applySpace(context, roots(context))
    }

    private fun applySpace(context: Context, roots: List<DriveRoot>) {
        roots.forEach { root -> measure(context, root)?.let { spaces[root.uuid] = it } }
        _state.update { current ->
            current.copy(
                drives = current.drives.map { drive ->
                    val space = spaces[driveUuid(drive.id)] ?: return@map drive
                    drive.copy(freeBytes = space.first, totalBytes = space.second)
                },
            )
        }
    }

    private fun measure(context: Context, root: DriveRoot): Pair<Long, Long>? = runCatching {
        val folder = DriveFolder(context, root.tree)
        DriveFiles.space(folder.root)
            ?: folder.list(folder.root).firstOrNull { !it.isDirectory }?.let { DriveFiles.space(it.uri) }
    }.getOrNull()

    /** Where the folder picker opens: the connected drive that has no allowed folder yet. */
    fun pickerStart(context: Context): Uri? {
        val allowed = roots(context).mapTo(hashSetOf()) { it.uuid }
        val volumes = removableVolumes(context)
        val uuid = (volumes.firstOrNull { it.uuid !in allowed } ?: volumes.firstOrNull())?.uuid ?: return null
        return DocumentsContract.buildDocumentUri(EXTERNAL_STORAGE_AUTHORITY, "$uuid:")
    }

    private fun dismissedDrives(context: Context) =
        context.getSharedPreferences("nuvio_drives_dismissed", Context.MODE_PRIVATE)

    actual fun dismissUnapproved() {
        val context = appContext ?: return
        val allowed = roots(context).mapTo(hashSetOf()) { it.uuid }
        val preferences = dismissedDrives(context)
        val dismissed = preferences.getStringSet("uuids", emptySet()).orEmpty() +
            removableVolumes(context).mapNotNull { it.uuid }.filterNot { it in allowed }
        preferences.edit().putStringSet("uuids", dismissed).apply()
        refresh()
    }

    private fun scan(context: Context, root: DriveRoot, checkActive: () -> Unit): List<DownloadItem> {
        val folder = DriveFolder(context, root.tree)
        val entries = folder.list(folder.root).associateBy { it.name }
        return entries.values.filter { it.name.endsWith(RECORD_SUFFIX) }.mapNotNull { recordEntry ->
            checkActive()
            val fileName = recordEntry.name.removeSuffix(RECORD_SUFFIX)
            val video = entries[fileName] ?: return@mapNotNull null
            val record = runCatching { decodeDriveRecord(folder.read(recordEntry.uri).decodeToString()) }.getOrNull()
                ?: return@mapNotNull null
            SIDE_FOLDERS.forEach { suffix ->
                val source = entries[fileName + suffix] ?: return@forEach
                runCatching { copyToDevice(folder, source.uri, File(shadowDirectory(context, root.uuid), fileName + suffix)) }
            }
            record.copy(
                driveId = driveVolumeId(root.uuid),
                fileName = fileName,
                localFileUri = videoUri(context, root.uuid, fileName).toString(),
                status = DownloadStatus.Completed,
                downloadedBytes = video.size,
                totalBytes = video.size,
                errorMessage = null,
                waitingForDrive = false,
            )
        }
    }

    private fun copyToDevice(folder: DriveFolder, directory: Uri, target: File) {
        target.mkdirs()
        folder.list(directory).filterNot { it.isDirectory }.forEach { entry ->
            val file = File(target, File(entry.name).name)
            // Earlier builds put addresses on the drive; take them off the first time it is read.
            if (entry.name == "record.json") {
                folder.delete(entry.uri)
                return@forEach
            }
            if (entry.name == "manifest.json") {
                val bytes = folder.read(entry.uri)
                val clean = driveSideFile(entry.name, bytes) ?: return@forEach
                if (!clean.contentEquals(bytes)) folder.write(directory, entry.name, clean)
                file.writeBytes(clean)
            } else if (file.length() != entry.size) {
                file.writeBytes(folder.read(entry.uri))
            }
        }
    }

    /** Where the device keeps its copy of a drive video's subtitles and pictures. */
    fun shadowDirectory(context: Context, uuid: String): File = File(context.filesDir, "drive-cache/${File(uuid).name}")

    fun videoUri(context: Context, uuid: String, fileName: String): Uri = Uri.Builder()
        .scheme("content")
        .authority("${context.packageName}.drive")
        .appendPath(uuid)
        .appendPath(fileName)
        .build()

    /** The drive id and file name in a drive video address, or null for any other address. */
    fun parseVideoUri(context: Context, uri: String?): Pair<String, String>? {
        if (uri == null || !uri.startsWith("content://${context.packageName}.drive/")) return null
        val segments = Uri.parse(uri).pathSegments
        return if (segments.size == 2) driveVolumeId(segments[0]) to segments[1] else null
    }

    /** The document behind a drive video address, when its drive is connected. */
    fun documentFor(context: Context, uri: Uri): Uri? {
        val (driveId, fileName) = parseVideoUri(context, uri.toString()) ?: return null
        val root = root(context, driveId) ?: return null
        val folder = DriveFolder(context, root.tree)
        return folder.find(folder.root, fileName)?.uri
    }

    /** A path-like stand-in for a video address, next to which the side folders are kept. */
    fun sidecarBase(videoUri: String): File {
        val context = appContext
        if (context != null) {
            parseVideoUri(context, videoUri)?.let { (driveId, fileName) ->
                return File(shadowDirectory(context, driveUuid(driveId)), File(fileName).name)
            }
        }
        return File(java.net.URI(videoUri))
    }

    /** Copies the finished video's side folders to the drive, and then its record, which makes it listed. */
    fun publishCompleted(context: Context, root: DriveRoot, item: DownloadItem) {
        val folder = DriveFolder(context, root.tree)
        SIDE_FOLDERS.forEach { suffix ->
            val files = File(shadowDirectory(context, root.uuid), item.fileName + suffix)
                .listFiles()?.filter { it.isFile }.orEmpty()
            if (files.isEmpty()) return@forEach
            val target = folder.directory(folder.root, item.fileName + suffix)
            files.forEach { file ->
                driveSideFile(file.name, file.readBytes())?.let { folder.write(target, file.name, it) }
            }
        }
        folder.write(folder.root, item.fileName + RECORD_SUFFIX, encodeDriveRecord(item).encodeToByteArray())
    }

    /**
     * Deletes a finished video and everything saved with it. False when the video is still there, which
     * then stays listed. Call off the main thread, and [refresh] after the last one.
     */
    fun delete(context: Context, driveId: String, fileName: String): Boolean {
        val root = root(context, driveId) ?: return false
        val folder = DriveFolder(context, root.tree)
        // A scan that is under way has read the folder already, and would list the video again.
        synchronized(this) { scanJob?.cancel() }
        // The video goes first: without it the record lists nothing, while a video without a record would
        // take up room that nobody can see.
        val video = folder.find(folder.root, fileName)
        if (video != null && !folder.delete(video.uri)) return false
        (listOf(RECORD_SUFFIX, ".part") + SIDE_FOLDERS).forEach { suffix ->
            folder.find(folder.root, fileName + suffix)?.let { folder.delete(it.uri) }
        }
        SIDE_FOLDERS.forEach { File(shadowDirectory(context, root.uuid), fileName + it).deleteRecursively() }
        _state.update { current ->
            current.copy(items = current.items.filterNot { it.driveId == driveId && it.fileName == fileName })
        }
        return true
    }

    /** Deletes what an unfinished download left on any connected drive. */
    fun deletePartial(context: Context, fileName: String) {
        roots(context).forEach { root -> deletePartial(context, fileName, root) }
    }

    fun deletePartial(context: Context, fileName: String, root: DriveRoot) {
        runCatching {
            val folder = DriveFolder(context, root.tree)
            folder.find(folder.root, "$fileName.part")?.let { folder.delete(it.uri) }
        }
    }

    /**
     * Remembers the folder the user picked. A "Nuvio" folder inside it is used when there is one, so
     * picking its parent on another device still finds the downloads.
     */
    fun allow(context: Context, tree: Uri): Boolean {
        if (tree.authority != EXTERNAL_STORAGE_AUTHORITY) return false
        val uuid = DocumentsContract.getTreeDocumentId(tree).substringBefore(':')
        if (removableVolumes(context).none { it.uuid == uuid }) return false
        context.contentResolver.takePersistableUriPermission(
            tree,
            Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION,
        )
        refresh()
        return true
    }
}

internal data class DriveEntry(val uri: Uri, val name: String, val isDirectory: Boolean, val size: Long)

/**
 * The allowed folder of a drive. Listing, creating and deleting go through Android's document
 * service; reading and writing go through the helper, so the app itself never holds a drive file open.
 */
@RequiresApi(26)
internal class DriveFolder(private val context: Context, private val tree: Uri) {
    private val resolver = context.contentResolver

    val root: Uri = run {
        val top = DocumentsContract.getTreeDocumentId(tree)
        val topUri = DocumentsContract.buildDocumentUriUsingTree(tree, top)
        val nested = query(DocumentsContract.buildDocumentUriUsingTree(tree, child(top, "Nuvio"))).firstOrNull()
        if (nested?.isDirectory == true) nested.uri else topUri
    }

    private fun child(parentId: String, name: String): String =
        if (parentId.endsWith(':')) parentId + name else "$parentId/$name"

    private fun query(uri: Uri): List<DriveEntry> = runCatching {
        val columns = arrayOf(
            DocumentsContract.Document.COLUMN_DOCUMENT_ID,
            DocumentsContract.Document.COLUMN_DISPLAY_NAME,
            DocumentsContract.Document.COLUMN_MIME_TYPE,
            DocumentsContract.Document.COLUMN_SIZE,
        )
        resolver.query(uri, columns, null, null, null)?.use { cursor ->
            buildList {
                while (cursor.moveToNext()) {
                    add(
                        DriveEntry(
                            uri = DocumentsContract.buildDocumentUriUsingTree(tree, cursor.getString(0)),
                            name = cursor.getString(1),
                            isDirectory = cursor.getString(2) == DocumentsContract.Document.MIME_TYPE_DIR,
                            size = cursor.getLong(3),
                        ),
                    )
                }
            }
        }.orEmpty()
    }.getOrDefault(emptyList())

    fun list(directory: Uri): List<DriveEntry> = query(
        DocumentsContract.buildChildDocumentsUriUsingTree(tree, DocumentsContract.getDocumentId(directory)),
    )

    fun find(directory: Uri, name: String): DriveEntry? = query(
        DocumentsContract.buildDocumentUriUsingTree(tree, child(DocumentsContract.getDocumentId(directory), name)),
    ).firstOrNull()

    private fun create(directory: Uri, name: String, mimeType: String): Uri =
        runCatching { DocumentsContract.createDocument(resolver, directory, mimeType, name) }.getOrNull()
            ?: throw IOException("Cannot create $name on the drive")

    fun directory(parent: Uri, name: String): Uri =
        find(parent, name)?.uri ?: create(parent, name, DocumentsContract.Document.MIME_TYPE_DIR)

    // The plain binary type keeps the name exactly as given, with no extension added.
    fun createFile(directory: Uri, name: String): Uri = create(directory, name, "application/octet-stream")

    fun delete(uri: Uri): Boolean = runCatching { DocumentsContract.deleteDocument(resolver, uri) }.getOrDefault(false)

    fun rename(uri: Uri, name: String): Uri =
        runCatching { DocumentsContract.renameDocument(resolver, uri, name) }.getOrNull()
            ?: throw IOException("Could not finalize the downloaded file")

    fun read(uri: Uri): ByteArray = ParcelFileDescriptor.AutoCloseInputStream(DriveFiles.open(uri, "r")).use { it.readBytes() }

    fun write(directory: Uri, name: String, bytes: ByteArray) {
        find(directory, name)?.let { delete(it.uri) }
        ParcelFileDescriptor.AutoCloseOutputStream(DriveFiles.open(createFile(directory, name), "rw")).use {
            it.write(bytes)
            it.fd.sync()
        }
    }
}

/** A download written straight to the drive. */
@RequiresApi(26)
internal class DriveDownloadTarget(context: Context, root: DriveRoot, private val fileName: String) : DownloadTarget {
    private val folder = DriveFolder(context, root.tree)
    private val partialName = "$fileName.part"

    val isComplete: Boolean get() = folder.find(folder.root, fileName) != null

    override fun partialLength(): Long = folder.find(folder.root, partialName)?.size ?: 0L

    override fun openPartial(append: Boolean): PartialOutput {
        var existing = folder.find(folder.root, partialName)
        // The helper's stand-in file cannot be truncated, so starting over makes a new file.
        if (!append && existing != null) {
            folder.delete(existing.uri)
            existing = null
        }
        val uri = existing?.uri ?: folder.createFile(folder.root, partialName)
        val descriptor = DriveFiles.open(uri, "rw")
        val stream = ParcelFileDescriptor.AutoCloseOutputStream(descriptor)
        if (append) stream.channel.position(existing?.size ?: 0L)
        return PartialOutput(stream) { stream.fd.sync() }
    }

    /** Gives the finished file its name and returns its size. */
    fun finish(): Long {
        folder.find(folder.root, partialName)?.let { folder.rename(it.uri, fileName) }
        return folder.find(folder.root, fileName)?.size ?: throw IOException("Could not finalize the downloaded file")
    }

    /** Copies a video already on the device to the drive. */
    suspend fun copyFrom(source: File, onBytes: (Long) -> Unit, checkActive: () -> Unit) {
        openPartial(append = false).use { output ->
            FileInputStream(source).use { input ->
                val buffer = ByteArray(256 * 1024)
                while (true) {
                    checkActive()
                    val read = input.read(buffer)
                    if (read < 0) break
                    output.stream.write(buffer, 0, read)
                    onBytes(read.toLong())
                }
            }
            output.sync()
        }
        finish()
    }
}

@Composable
internal actual fun rememberDriveFolderPicker(): () -> Unit {
    val context = LocalContext.current
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri != null && Build.VERSION.SDK_INT >= 26) {
            DownloadsDrive.initialize(context)
            DownloadsDrive.allow(context, uri)
        }
    }
    return { runCatching { launcher.launch(DownloadsDrive.pickerStart(context)) } }
}
