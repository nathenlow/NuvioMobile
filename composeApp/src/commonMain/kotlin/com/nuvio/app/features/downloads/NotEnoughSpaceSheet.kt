package com.nuvio.app.features.downloads

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Compress
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.Smartphone
import androidx.compose.material.icons.rounded.Usb
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.nuvio.app.core.ui.NuvioBottomSheetActionRow
import com.nuvio.app.core.ui.NuvioBottomSheetDivider
import com.nuvio.app.core.ui.NuvioModalBottomSheet
import com.nuvio.app.core.ui.NuvioToastController
import com.nuvio.app.core.ui.nuvioSafeBottomPadding
import com.nuvio.app.features.watchprogress.WatchProgressRepository
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import nuvio.composeapp.generated.resources.*
import org.jetbrains.compose.resources.stringResource

/** A video about to be downloaded, in watching order. */
internal data class SpaceRequest(val key: String, val label: String, val bytes: Long?)

/** Where new downloads go and how much room is left there once the unfinished ones are in. */
internal data class DownloadRoom(val volume: DownloadStorageVolume?, val free: Long)

/**
 * What [items] still have to write to a storage. A download that is moved to a drive once it has
 * finished needs its whole size there until the move is done, however much of it is on the device.
 */
internal fun pendingBytes(items: List<DownloadItem>, volumeId: String, boundFor: (DownloadItem) -> String): Long {
    val waiting = items.filter {
        it.moveToDriveId == volumeId || (it.status != DownloadStatus.Completed && boundFor(it) == volumeId)
    }
    return estimateDownloadSizes(waiting.map { it.totalBytes }).zip(waiting).sumOf { (size, item) ->
        val written = if (item.moveToDriveId == volumeId) 0L else item.downloadedBytes
        (size - written).coerceAtLeast(0L)
    }
}

/** The room on a storage, less what is already waiting to be written to it. */
internal fun downloadRoom(volumeId: String): DownloadRoom {
    val volumes = DownloadsRepository.storageVolumes()
    val volume = volumes.firstOrNull { it.id == volumeId } ?: return DownloadRoom(null, 0L)
    val pending = pendingBytes(DownloadsRepository.uiState.value.items, volumeId, DownloadsRepository::storageBoundFor)
    return DownloadRoom(volume, (volume.freeBytes - pending - DOWNLOAD_SPACE_MARGIN_BYTES).coerceAtLeast(0L))
}

/** [downloadRoom], kept up to date off the main thread, as it looks at every storage. */
@Composable
private fun rememberDownloadRoom(volumeId: String, downloads: DownloadsUiState, drives: DriveState): DownloadRoom = key(volumeId) {
    produceState(remember { downloadRoom(volumeId) }, downloads.items, downloads.storageRevision, drives) {
        value = withContext(Dispatchers.Default) { downloadRoom(volumeId) }
    }.value
}

/** True when [requests] will not all fit on [storageId]. An unplugged drive cannot be checked. */
internal fun needsSpacePrompt(requests: List<SpaceRequest>, storageId: String): Boolean {
    val room = downloadRoom(storageId)
    if (room.volume == null) return false
    // A drive that does not report its size is not second-guessed.
    if (room.volume.totalBytes <= 0L) return false
    return estimateDownloadSizes(requests.map { it.bytes }).sum() > room.free
}

/**
 * Asked before queueing more than fits. [onQueue] gets the videos to download, each with the storage
 * it goes to; storage is never switched without the user choosing it here.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun NotEnoughSpaceSheet(
    requests: List<SpaceRequest>,
    /** Where the videos were going to be saved. */
    selectedId: String,
    onQueue: (Map<String, String>) -> Unit,
    onDismiss: () -> Unit,
    /** Picks smaller files where there are any; null where there is nothing to pick from. */
    onChooseSmaller: (() -> Unit)? = null,
) {
    val driveState by DownloadsDrive.state.collectAsStateWithLifecycle()
    val downloads by DownloadsRepository.uiState.collectAsStateWithLifecycle()
    val progress by remember {
        WatchProgressRepository.ensureLoaded()
        WatchProgressRepository.uiState
    }.collectAsStateWithLifecycle()
    val pickDriveFolder = rememberDriveFolderPicker()

    val room = rememberDownloadRoom(selectedId, downloads, driveState)
    val sizes = estimateDownloadSizes(requests.map { it.bytes })
    val total = sizes.sum()
    val fitting = countThatFit(sizes, room.free)

    // The other side of a split: a connected drive, or the device when a drive is the chosen storage.
    val otherId = if (isDriveVolumeId(selectedId)) "internal" else driveState.drives
        // A folder allowed on the selected SD card is the same storage.
        .firstOrNull { selectedId != "volume:" + driveUuid(it.id) }?.id
    val other = otherId?.let { rememberDownloadRoom(it, downloads, driveState) }

    val watched = remember(downloads.items, progress) {
        downloads.items.filter { !it.isOnDriveLibrary }.groupBy { it.parentMetaId }
            .flatMap { (showId, items) -> items.watchedDownloadsOf(showId, progress) }
    }

    // Set once the user opens the split, then changed by tapping a video.
    var split by remember { mutableStateOf<Map<String, String>?>(null) }
    val connectMessage = stringResource(Res.string.downloads_storage_connect_drive_message)

    fun queueAll(volumeId: String, count: Int = requests.size) {
        onQueue(requests.take(count).associate { it.key to volumeId })
    }

    val name = room.volume?.let { downloadStorageName(it) }.orEmpty()
    val needed = formatStorageBytes(total).let {
        if (requests.any { request -> request.bytes == null }) stringResource(Res.string.downloads_space_about, it) else it
    }

    NuvioModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(bottom = nuvioSafeBottomPadding(16.dp)),
        ) {
            Text(
                text = stringResource(Res.string.downloads_space_title),
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.padding(horizontal = 20.dp, vertical = 8.dp),
            )
            Text(
                text = stringResource(Res.string.downloads_space_message, needed, formatStorageBytes(room.free), name),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 20.dp, vertical = 4.dp),
            )
            NuvioBottomSheetDivider()

            val assignment = split
            if (assignment != null && other?.volume != null) {
                requests.forEachIndexed { index, request ->
                    val target = assignment[request.key] ?: selectedId
                    NuvioBottomSheetActionRow(
                        icon = if (isDriveVolumeId(target)) Icons.Rounded.Usb else Icons.Rounded.Smartphone,
                        title = request.label,
                        onClick = {
                            val moved = if (target == selectedId) other.volume.id else selectedId
                            split = assignment + (request.key to moved)
                        },
                        trailingContent = {
                            Text(
                                text = formatStorageBytes(sizes[index]),
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        },
                    )
                }
                NuvioBottomSheetDivider()
                NuvioBottomSheetActionRow(
                    icon = Icons.Rounded.Download,
                    title = stringResource(Res.string.downloads_space_download_split),
                    onClick = { onQueue(assignment) },
                )
                return@Column
            }

            // Offered only when the other storage can take everything left over.
            if (other?.volume != null && fitting > 0 && fitting < requests.size && sizes.drop(fitting).sum() <= other.free) {
                NuvioBottomSheetActionRow(
                    icon = Icons.Rounded.Usb,
                    title = stringResource(Res.string.downloads_space_split, name, downloadStorageName(other.volume)),
                    onClick = {
                        split = requests.mapIndexed { index, request ->
                            request.key to if (index < fitting) selectedId else other.volume.id
                        }.toMap()
                    },
                )
            }
            if (other?.volume != null && total <= other.free) {
                NuvioBottomSheetActionRow(
                    icon = if (isDriveVolumeId(other.volume.id)) Icons.Rounded.Usb else Icons.Rounded.Smartphone,
                    title = stringResource(Res.string.downloads_space_save_to, downloadStorageName(other.volume)),
                    onClick = { queueAll(other.volume.id) },
                )
            }
            if (fitting > 0 && fitting < requests.size) {
                NuvioBottomSheetActionRow(
                    icon = Icons.Rounded.Download,
                    title = stringResource(Res.string.downloads_space_what_fits, fitting, requests.size),
                    onClick = { queueAll(selectedId, fitting) },
                )
            }
            if (watched.isNotEmpty()) {
                NuvioBottomSheetActionRow(
                    icon = Icons.Rounded.Delete,
                    title = stringResource(
                        Res.string.downloads_space_delete_watched,
                        watched.size,
                        formatStorageBytes(watched.sumOf { it.sizeOnDiskBytes }),
                    ),
                    onClick = { DownloadsRepository.deleteDownloads(watched.mapTo(hashSetOf()) { it.id }) },
                )
            }
            if (onChooseSmaller != null) {
                NuvioBottomSheetActionRow(
                    icon = Icons.Rounded.Compress,
                    title = stringResource(Res.string.downloads_space_smaller),
                    onClick = onChooseSmaller,
                )
            }
            if (DownloadsDrive.supported && driveState.drives.isEmpty()) {
                NuvioBottomSheetActionRow(
                    icon = Icons.Rounded.Usb,
                    title = stringResource(
                        if (driveState.unapprovedLabel != null) Res.string.downloads_storage_add_drive
                        else Res.string.downloads_storage_connect_drive,
                    ),
                    onClick = {
                        if (driveState.unapprovedLabel != null) {
                            pickDriveFolder()
                        } else {
                            DownloadsDrive.refresh()
                            NuvioToastController.show(connectMessage)
                        }
                    },
                )
            }
            NuvioBottomSheetActionRow(
                icon = Icons.Rounded.Download,
                title = stringResource(Res.string.downloads_space_continue),
                onClick = { queueAll(selectedId) },
            )
        }
    }
}
