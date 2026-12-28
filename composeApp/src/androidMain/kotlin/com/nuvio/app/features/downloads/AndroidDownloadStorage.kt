package com.nuvio.app.features.downloads

import android.content.Context
import android.os.Environment
import android.os.storage.StorageManager
import java.io.File

internal data class AndroidStorageVolume(
    val id: String,
    val label: String,
    val directory: File,
    val removable: Boolean,
    val freeBytes: Long,
    val totalBytes: Long,
)

/**
 * Where downloads can live: the app's private storage, or the app folder on a removable SD card or
 * USB drive. The folder on the device's own shared storage is left out, as it is the same disk as the
 * private storage and only less safe.
 */
internal object AndroidDownloadStorage {
    const val INTERNAL_ID = "internal"
    private const val DOWNLOADS_FOLDER = "downloads"

    fun volumes(context: Context): List<AndroidStorageVolume> {
        val internalRoot = context.filesDir
        val result = mutableListOf(
            AndroidStorageVolume(
                id = INTERNAL_ID,
                label = "",
                directory = File(internalRoot, DOWNLOADS_FOLDER),
                removable = false,
                freeBytes = internalRoot.usableSpace,
                totalBytes = internalRoot.totalSpace,
            ),
        )
        val manager = context.getSystemService(StorageManager::class.java)
        // The first entry is the shared storage of the device itself; the others are SD cards and USB drives.
        context.getExternalFilesDirs(null).drop(1).filterNotNull().forEach { root ->
            if (Environment.getExternalStorageState(root) != Environment.MEDIA_MOUNTED) return@forEach
            val volume = runCatching { manager?.getStorageVolume(root) }.getOrNull()
            result += AndroidStorageVolume(
                id = "volume:" + (volume?.uuid ?: root.path.hashCode().toString()),
                label = volume?.getDescription(context)?.takeIf { it.isNotBlank() } ?: "External storage",
                directory = File(root, DOWNLOADS_FOLDER),
                removable = true,
                freeBytes = root.usableSpace,
                totalBytes = root.totalSpace,
            )
        }
        return result
    }

    /**
     * The volume new downloads go to: [chosenId] when one was chosen for the download, otherwise the
     * setting's. The private storage when that one is not connected.
     */
    fun currentVolume(context: Context, chosenId: String? = null): AndroidStorageVolume {
        val all = volumes(context)
        val wanted = chosenId ?: DownloadsStorage.loadStorageVolumeId() ?: INTERNAL_ID
        return all.firstOrNull { it.id == wanted } ?: all.first()
    }

    /**
     * The storage a download belongs to, connected or not. It keeps to the one it was [startedOn] even
     * after the chosen storage changes; one that has not started goes to the storage chosen for it, or
     * the setting's.
     */
    fun volumeIdFor(context: Context, item: DownloadItem, startedOn: String?): String {
        startedOn?.let { return it }
        val wanted = (item.chosenStorageId ?: DownloadsStorage.loadStorageVolumeId())
            ?.takeUnless(::isDriveVolumeId) ?: INTERNAL_ID
        val fileName = item.fileName
        // Downloads from before the storage was recorded are found by their file.
        return volumes(context).sortedByDescending { it.id == wanted }.firstOrNull { volume ->
            File(volume.directory, "$fileName.part").exists() || File(volume.directory, fileName).exists()
        }?.id ?: wanted
    }

    /** The storage a download is written to, or null while it is not connected. */
    fun volumeFor(context: Context, item: DownloadItem, startedOn: String?): AndroidStorageVolume? {
        val id = volumeIdFor(context, item, startedOn)
        return volumes(context).firstOrNull { it.id == id }
    }

    fun volumeIdOf(context: Context, file: File): String? {
        val path = file.absoluteFile.path
        return volumes(context).firstOrNull { path.startsWith(it.directory.absolutePath + File.separator) }?.id
    }

    /** True for a file on removable storage that is not mounted now (an SD card taken out). */
    fun isOnDisconnectedStorage(context: Context, file: File): Boolean {
        val path = file.absoluteFile.path
        if (volumeIdOf(context, file) != null) return false
        return path.startsWith("/storage/") && !path.startsWith("/storage/emulated/")
    }
}
