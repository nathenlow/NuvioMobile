package com.nuvio.app.features.downloads

import androidx.compose.runtime.Composable
import kotlinx.coroutines.flow.StateFlow
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

/*
 * Downloads kept on a USB drive or SD card folder the user allowed. The folder is the source of
 * truth: each finished video has a record next to it, so any device can list it while the drive is
 * connected, and it leaves the list when the drive does.
 */

/** What is known about drives right now. */
data class DriveState(
    /** Connected drives whose folder the app may use. */
    val drives: List<DownloadStorageVolume> = emptyList(),
    /** The name of a connected removable drive with no allowed folder yet, if there is one. */
    val unapprovedLabel: String? = null,
    /** Finished downloads found on the connected drives. */
    val items: List<DownloadItem> = emptyList(),
    /** The connected cards by storage id, whether or not a folder on them was allowed. */
    val cards: Set<String> = emptySet(),
)

internal expect object DownloadsDrive {
    val supported: Boolean
    /** Whether the system reports drives as they are plugged in; otherwise the user picks the folder. */
    val detectsDrives: Boolean
    val state: StateFlow<DriveState>
    fun refresh()

    /** Reads the room on each connected drive again; it changes with everything written or deleted. */
    fun updateSpace()
    /** Stops offering the connected drive that has no allowed folder. */
    fun dismissUnapproved()
}

/** Returns an action that asks the user to allow a folder on the drive. */
@Composable
internal expect fun rememberDriveFolderPicker(): () -> Unit

private const val DRIVE_ID_PREFIX = "drive:"

fun isDriveVolumeId(volumeId: String?): Boolean = volumeId?.startsWith(DRIVE_ID_PREFIX) == true

internal fun driveVolumeId(uuid: String): String = DRIVE_ID_PREFIX + uuid

internal fun driveUuid(driveId: String): String = driveId.removePrefix(DRIVE_ID_PREFIX)

/** A finished download that lives on a drive. It is listed from the drive, never saved on the device. */
val DownloadItem.isOnDriveLibrary: Boolean
    get() = driveId != null && status == DownloadStatus.Completed

/**
 * The list the library shows: the device's own downloads, then what the connected drives hold. A
 * title that is finished on the device is listed once, as the device's copy.
 */
internal fun mergeDriveLibrary(local: List<DownloadItem>, drive: List<DownloadItem>): List<DownloadItem> {
    if (drive.isEmpty()) return local
    val seen = local.filter { it.status == DownloadStatus.Completed }.mapTo(hashSetOf()) { it.logicalContentKey }
    // A download that has just reached the drive can be in both lists for a moment.
    val ids = local.mapTo(hashSetOf()) { it.id }
    return local + drive.filter { it.id !in ids && seen.add(it.logicalContentKey) }
}

private val driveRecordJson = Json {
    ignoreUnknownKeys = true
    encodeDefaults = true
}

/**
 * The record saved on the drive. Stream addresses and headers are left out, as they can hold account
 * keys and anyone with the drive could read them.
 */
internal fun encodeDriveRecord(item: DownloadItem): String = driveRecordJson.encodeToString(
    item.copy(
        sourceUrl = "",
        sourceHeaders = emptyMap(),
        sourceResponseHeaders = emptyMap(),
        torrentSource = null,
        subtitleRequests = emptyList(),
        sourceSubtitles = emptyList(),
        // Holds the add-on's address, which often carries an account key.
        providerAddonId = null,
        localFileUri = null,
        driveId = null,
        moveToDriveId = null,
        chosenStorageId = null,
    ),
)

internal fun decodeDriveRecord(text: String): DownloadItem? =
    runCatching { driveRecordJson.decodeFromString<DownloadItem>(text) }.getOrNull()

/** Whether subtitles and pictures can be saved beside this video: a device file or a drive video. */
internal fun String.hasSideFiles(): Boolean =
    startsWith("file:") || (startsWith("content://") && removePrefix("content://").substringBefore('/').endsWith(".drive"))

/**
 * What of a file saved beside a video may go on a drive, which other people and devices can read.
 * Null keeps the file off it: the download record holds the stream and add-on addresses.
 */
internal fun driveSideFile(name: String, bytes: ByteArray): ByteArray? = when (name) {
    "record.json" -> null
    "manifest.json" -> DownloadSubtitles.manifestWithoutAddresses(bytes.decodeToString())?.encodeToByteArray()
    else -> bytes
}
