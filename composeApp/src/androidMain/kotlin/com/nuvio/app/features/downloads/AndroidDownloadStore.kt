package com.nuvio.app.features.downloads

import android.util.AtomicFile
import android.util.Log
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import java.util.UUID
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

@Serializable
internal data class AndroidDownloadTransfer(
    val item: DownloadItem,
    val jobId: Int,
    val generation: String,
    val validator: String? = null,
    val retryCount: Int = 0,
    /** Waiting for a free slot under the concurrent download limit; no job is scheduled yet. */
    val queued: Boolean = false,
    /** Position in the waiting line; lower starts first. */
    val queueOrder: Long = 0L,
    /** The job carrying this download when it is another download's, which went on with this one. */
    val carrierJobId: Int? = null,
    /** Stopped with "Pause all" in the notification, so "Resume all" there starts it again. */
    val pausedWithAll: Boolean = false,
    /** The device or card this download has begun to write to, which it then waits for when it is gone. */
    val storageId: String? = null,
)

internal class AndroidDownloadStore(private val directory: File) {
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
    private val lock = Any()
    private val state = MutableStateFlow(load())
    val transfers = state.asStateFlow()

    fun get(fileName: String): AndroidDownloadTransfer? = state.value[fileName]

    fun begin(item: DownloadItem): AndroidDownloadTransfer = synchronized(lock) {
        val previous = get(item.fileName)?.takeIf { it.item.id == item.id }
        if (previous?.item?.status == DownloadStatus.Downloading) return@synchronized previous
        // Another storage was chosen since: that one counts, also if the old one comes back first. Without
        // a choice it goes on where it started, unless that was only the choice that has been taken back.
        val storageId = item.chosenStorageId?.takeUnless(::isDriveVolumeId)
            ?: previous?.storageId?.takeIf { item.driveId == null && it != previous.item.chosenStorageId }
        val sameStorage = previous?.storageId == storageId && previous?.item?.driveId == item.driveId
        val transfer = AndroidDownloadTransfer(
            item = item.copy(
                status = DownloadStatus.Downloading,
                errorMessage = null,
                localFileUri = null,
                waitingForDrive = false,
                waitingForSpace = false,
            ),
            jobId = previous?.jobId?.takeIf { id -> state.value.values.none { it.carrierJobId == id } } ?: nextJobId(),
            generation = UUID.randomUUID().toString(),
            validator = previous?.validator?.takeIf { sameStorage },
            storageId = storageId,
        )
        save(transfer)
        transfer
    }

    private fun nextJobId(): Int =
        (state.value.values.maxOfOrNull { maxOf(it.jobId, it.carrierJobId ?: 0) } ?: 0) + 1

    fun update(
        fileName: String,
        generation: String,
        transform: (AndroidDownloadTransfer) -> AndroidDownloadTransfer,
    ): AndroidDownloadTransfer? = synchronized(lock) {
        val current = get(fileName)?.takeIf { it.generation == generation } ?: return@synchronized null
        transform(current).also(::save)
    }

    fun remove(fileName: String) = synchronized(lock) {
        AtomicFile(recordFile(fileName)).delete()
        state.value = state.value - fileName
    }

    /** A full storage must not stop the app, so a state that cannot be written is kept in memory only. */
    private fun save(transfer: AndroidDownloadTransfer) {
        try {
            write(transfer)
        } catch (error: IOException) {
            Log.w("Downloads", "Could not save the state of a download", error)
        }
        state.value = state.value + (transfer.item.fileName to transfer)
    }

    private fun write(transfer: AndroidDownloadTransfer) {
        if (!directory.isDirectory && !directory.mkdirs()) throw IOException("Cannot create download state directory")
        val file = AtomicFile(recordFile(transfer.item.fileName))
        val output = file.startWrite()
        try {
            output.write(json.encodeToString(transfer).toByteArray())
            file.finishWrite(output)
        } catch (error: Throwable) {
            file.failWrite(output)
            throw error
        }
    }

    private fun load(): Map<String, AndroidDownloadTransfer> = directory.listFiles().orEmpty()
        .filter { it.name.endsWith(".json") || it.name.endsWith(".json.bak") }
        .map { File(it.path.removeSuffix(".bak")) }
        .distinct()
        .mapNotNull { file ->
            runCatching {
                json.decodeFromString<AndroidDownloadTransfer>(AtomicFile(file).readFully().decodeToString())
            }.getOrNull()
        }.associateBy { it.item.fileName }

    private fun recordFile(fileName: String): File {
        val key = MessageDigest.getInstance("SHA-256").digest(fileName.toByteArray())
            .joinToString("") { "%02x".format(it) }
        return File(directory, "$key.json")
    }
}
