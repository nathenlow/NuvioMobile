package com.nuvio.app.features.downloads

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.SdStorage
import androidx.compose.material.icons.rounded.Smartphone
import androidx.compose.material.icons.rounded.Usb
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.nuvio.app.core.i18n.localizedByteUnit
import com.nuvio.app.core.ui.DialogButton
import com.nuvio.app.core.ui.DialogButtons
import com.nuvio.app.core.ui.DialogSurface
import com.nuvio.app.core.ui.NuvioBottomSheetActionRow
import com.nuvio.app.core.ui.NuvioBottomSheetDivider
import com.nuvio.app.core.ui.NuvioModalBottomSheet
import com.nuvio.app.core.ui.NuvioStatusModal
import com.nuvio.app.core.ui.NuvioToastController
import com.nuvio.app.core.ui.dismissNuvioBottomSheet
import com.nuvio.app.core.ui.nuvioSafeBottomPadding
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import nuvio.composeapp.generated.resources.*
import org.jetbrains.compose.resources.getString
import org.jetbrains.compose.resources.stringResource

/** The name to show for a storage: known ids are named here, removable ones by the system. */
@Composable
fun downloadStorageName(volume: DownloadStorageVolume): String =
    if (volume.id == "internal") stringResource(Res.string.downloads_storage_internal) else volume.label

/** "1.4 GB" style size for storage screens. */
@Composable
fun formatStorageBytes(bytes: Long): String {
    val gb = 1024.0 * 1024.0 * 1024.0
    val mb = 1024.0 * 1024.0
    return when {
        bytes >= gb -> "${((bytes / gb) * 10).toLong() / 10.0} ${localizedByteUnit("GB")}"
        bytes >= mb -> "${(bytes / mb).toLong()} ${localizedByteUnit("MB")}"
        else -> "${bytes / 1024} ${localizedByteUnit("KB")}"
    }
}

/**
 * Pick where new downloads are saved, and optionally move the existing ones there. Moving runs in
 * the background of the app and shows its progress in [DownloadStorageMigrationDialog].
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DownloadStorageSheet(onDismiss: () -> Unit) {
    val downloads by remember {
        DownloadsRepository.ensureLoaded()
        DownloadsRepository.uiState
    }.collectAsStateWithLifecycle()
    val driveState by DownloadsDrive.state.collectAsStateWithLifecycle()
    val volumes = remember(driveState.drives) { DownloadsRepository.storageVolumes() }
    var selectedId by remember { mutableStateOf(DownloadsRepository.selectedStorageVolumeId()) }
    /** The storage to ask about, with the downloads that could move there. */
    var moveTarget by remember { mutableStateOf<Pair<DownloadStorageVolume, List<DownloadItem>>?>(null) }
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val scope = rememberCoroutineScope()
    val dismiss: () -> Unit = {
        scope.launch { dismissNuvioBottomSheet(sheetState = sheetState, onDismiss = onDismiss) }
    }
    // Finding the files takes long with many downloads on a slow card or drive, so not on the main thread, and
    // not again for every bit of progress.
    val placed = downloads.items.map { it.copy(downloadedBytes = 0L, totalBytes = null, updatedAtEpochMs = 0L) }
    val counts by produceState<Map<String, Int>?>(null, placed, volumes) {
        value = withContext(Dispatchers.Default) {
            val held = placed.groupingBy { DownloadsRepository.storageVolumeIdOf(it) }.eachCount()
            volumes.associate { it.id to (held[it.id] ?: 0) }
        }
    }
    val outsideSelected by produceState(0, placed, selectedId) {
        value = withContext(Dispatchers.Default) { DownloadsRepository.downloadsOutsideStorage(selectedId).size }
    }
    fun offerMove(volume: DownloadStorageVolume) {
        scope.launch {
            val outside = withContext(Dispatchers.Default) { DownloadsRepository.downloadsOutsideStorage(volume.id) }
            // Another one may have been picked meanwhile.
            if (outside.isNotEmpty() && selectedId == volume.id) moveTarget = volume to outside
        }
    }

    // iOS draws a sheet above dialogs, so the sheet makes way for the question about moving.
    if (moveTarget == null) {
        NuvioModalBottomSheet(onDismissRequest = dismiss, sheetState = sheetState) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(bottom = nuvioSafeBottomPadding(16.dp)),
            ) {
                Text(
                    text = stringResource(Res.string.downloads_storage_title),
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.padding(horizontal = 20.dp, vertical = 8.dp),
                )
                Text(
                    text = stringResource(Res.string.downloads_storage_sheet_description),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 20.dp, vertical = 4.dp),
                )
                NuvioBottomSheetDivider()
                Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
                    StorageRows(
                        volumes = volumes,
                        driveState = driveState,
                        selectedId = selectedId,
                        counts = counts,
                        onSelect = { volume ->
                            DownloadsRepository.selectStorageVolume(volume.id)
                            selectedId = volume.id
                            offerMove(volume)
                        },
                    )
                    if (outsideSelected > 0) {
                        NuvioBottomSheetDivider()
                        NuvioBottomSheetActionRow(
                            icon = Icons.Rounded.Download,
                            title = stringResource(Res.string.downloads_storage_move_here),
                            onClick = { volumes.firstOrNull { it.id == selectedId }?.let(::offerMove) },
                            trailingContent = {
                                Text(
                                    text = stringResource(Res.string.downloads_storage_move_here_description, outsideSelected),
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            },
                        )
                    }
                }
            }
        }
    }

    moveTarget?.let { (target, outside) ->
        val bytes = outside.sumOf { it.totalBytes ?: it.downloadedBytes }
        NuvioStatusModal(
            title = stringResource(Res.string.downloads_storage_move_title),
            message = stringResource(
                Res.string.downloads_storage_move_message,
                outside.size,
                formatStorageBytes(bytes),
                downloadStorageName(target),
            ),
            isVisible = true,
            confirmText = stringResource(Res.string.downloads_storage_move_confirm),
            dismissText = stringResource(Res.string.downloads_storage_keep),
            onConfirm = {
                moveTarget = null
                startStorageMove(target)
                onDismiss()
            },
            onDismiss = { moveTarget = null },
        )
    }
}

/** The storages to pick from, then the way to add a drive. */
@Composable
private fun StorageRows(
    volumes: List<DownloadStorageVolume>,
    driveState: DriveState,
    selectedId: String?,
    onSelect: (DownloadStorageVolume) -> Unit,
    /** How many downloads each storage holds, where that is worth showing. */
    counts: Map<String, Int>? = null,
) {
    val pickDriveFolder = rememberDriveFolderPicker()
    volumes.forEach { volume ->
        NuvioBottomSheetActionRow(
            icon = downloadStorageIcon(volume),
            title = downloadStorageName(volume),
            selected = volume.id == selectedId,
            onClick = { onSelect(volume) },
            trailingContent = {
                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    if (counts != null) {
                        Text(
                            text = stringResource(Res.string.downloads_storage_count, counts[volume.id] ?: 0),
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurface,
                        )
                    }
                    if (volume.sizeKnown) {
                        Text(
                            text = stringResource(Res.string.downloads_storage_free, formatStorageBytes(volume.freeBytes)),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            },
        )
    }
    if (!DownloadsDrive.supported) return
    // The chosen drive stays chosen while unplugged, so say so.
    if (isDriveVolumeId(selectedId) && volumes.none { it.id == selectedId }) {
        NuvioBottomSheetActionRow(
            icon = Icons.Rounded.Usb,
            title = stringResource(Res.string.downloads_storage_drive_missing),
            selected = true,
            onClick = {},
        )
    }
    if (driveState.unapprovedLabel != null || !DownloadsDrive.detectsDrives) {
        NuvioBottomSheetActionRow(
            icon = Icons.Rounded.Usb,
            title = stringResource(Res.string.downloads_storage_add_drive),
            onClick = pickDriveFolder,
            trailingContent = {
                Text(
                    text = stringResource(Res.string.downloads_storage_add_drive_description),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            },
        )
    } else if (driveState.drives.isEmpty()) {
        val connectMessage = stringResource(Res.string.downloads_storage_connect_drive_message)
        NuvioBottomSheetActionRow(
            icon = Icons.Rounded.Usb,
            title = stringResource(Res.string.downloads_storage_connect_drive),
            onClick = {
                // The row turns into "Add a USB drive" as soon as one is detected.
                DownloadsDrive.refresh()
                NuvioToastController.show(connectMessage)
            },
        )
    }
}

/**
 * The storage a page's downloads go to: the one [chosenId] picked there, or the setting's. A drive stays
 * chosen while it is unplugged, as its downloads wait for it; another storage that is gone does not.
 */
internal fun effectiveStorageId(chosenId: String?, volumes: List<DownloadStorageVolume>, settingId: String): String =
    listOfNotNull(chosenId, chosenId?.let(::sameCardAsDrive))
        .firstOrNull { id -> isDriveVolumeId(chosenId) || volumes.any { it.id == id } } ?: settingId

/** An SD card is listed as a drive instead once the user allows a folder on it. */
private fun sameCardAsDrive(volumeId: String): String = driveVolumeId(volumeId.removePrefix("volume:"))

/** Pick where some downloads are saved. The setting stays as it is. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ChooseDownloadStorageSheet(
    /** Null when nothing is chosen yet. */
    selectedId: String?,
    onSelect: (String) -> Unit,
    onDismiss: () -> Unit,
    title: String = stringResource(Res.string.bulk_download_storage_title),
    description: String = stringResource(Res.string.bulk_download_storage_description),
) {
    val driveState by DownloadsDrive.state.collectAsStateWithLifecycle()
    val volumes = remember(driveState) { DownloadsRepository.storageVolumes() }
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val scope = rememberCoroutineScope()
    val dismiss: () -> Unit = {
        scope.launch { dismissNuvioBottomSheet(sheetState = sheetState, onDismiss = onDismiss) }
    }
    NuvioModalBottomSheet(onDismissRequest = dismiss, sheetState = sheetState) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(bottom = nuvioSafeBottomPadding(16.dp)),
        ) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.padding(horizontal = 20.dp, vertical = 8.dp),
            )
            Text(
                text = description,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 20.dp, vertical = 4.dp),
            )
            NuvioBottomSheetDivider()
            StorageRows(
                volumes = volumes,
                driveState = driveState,
                selectedId = selectedId,
                onSelect = { volume ->
                    onSelect(volume.id)
                    dismiss()
                },
            )
        }
    }
}

internal fun downloadStorageIcon(volume: DownloadStorageVolume): ImageVector = when {
    isDriveVolumeId(volume.id) -> Icons.Rounded.Usb
    volume.removable -> Icons.Rounded.SdStorage
    else -> Icons.Rounded.Smartphone
}

internal fun startStorageMove(target: DownloadStorageVolume, ids: Set<String>? = null) {
    DownloadsRepository.startMoveToStorage(target.id, ids = ids, onResult = { result ->
        val message = when (result) {
            is StorageMoveResult.Done -> when {
                result.moved == 0 && result.failed == 0 -> null
                result.failed > 0 -> getStringBlocking { getString(Res.string.downloads_storage_moved_failed, result.moved, result.failed) }
                else -> getStringBlocking { getString(Res.string.downloads_storage_moved, result.moved) }
            }
            StorageMoveResult.ActiveDownloads -> getStringBlocking { getString(Res.string.downloads_storage_active) }
            is StorageMoveResult.NotEnoughSpace -> getStringBlocking {
                getString(
                    Res.string.downloads_storage_no_space,
                    target.label.ifBlank { getString(Res.string.downloads_storage_internal) },
                    formatBytesPlain(result.neededBytes),
                    formatBytesPlain(result.freeBytes),
                )
            }
            StorageMoveResult.NotConnected -> getStringBlocking { getString(Res.string.downloads_storage_not_connected) }
            StorageMoveResult.Busy -> getStringBlocking { getString(Res.string.downloads_storage_busy) }
        }
        message?.let(NuvioToastController::show)
        if (result is StorageMoveResult.Done) message?.let(DownloadsPlatformDownloader::onStorageMoveFinished)
    })
}

private fun getStringBlocking(block: suspend () -> String): String =
    kotlinx.coroutines.runBlocking { block() }

private fun formatBytesPlain(bytes: Long): String {
    val gb = 1024.0 * 1024.0 * 1024.0
    return if (bytes >= gb) "${((bytes / gb) * 10).toLong() / 10.0} GB" else "${bytes / (1024 * 1024)} MB"
}

/** Shown while downloads are being moved; moving carries on in the background if it is left open. */
@Composable
fun DownloadStorageMigrationDialog() {
    val state by DownloadsRepository.storageMigration.collectAsStateWithLifecycle()
    if (!state.running || state.hidden) return
    DialogSurface(
        onDismissRequest = DownloadsRepository::hideStorageMove,
        title = stringResource(Res.string.downloads_storage_moving),
    ) {
        Text(
            text = state.currentTitle.orEmpty(),
            style = MaterialTheme.typography.bodyLarge,
            color = MaterialTheme.colorScheme.onSurface,
        )
        LinearProgressIndicator(
            progress = {
                if (state.totalBytes > 0L) (state.movedBytes.toFloat() / state.totalBytes.toFloat()).coerceIn(0f, 1f) else 0f
            },
            modifier = Modifier.fillMaxWidth(),
        )
        Text(
            text = stringResource(
                Res.string.downloads_storage_moving_progress,
                (state.doneItems + 1).coerceAtMost(state.totalItems),
                state.totalItems,
                formatStorageBytes(state.movedBytes),
                formatStorageBytes(state.totalBytes),
            ),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        DialogButtons {
            DialogButton(
                text = stringResource(Res.string.action_cancel),
                onClick = DownloadsRepository::cancelStorageMove,
            )
            DialogButton(
                text = stringResource(Res.string.downloads_storage_move_hide),
                onClick = DownloadsRepository::hideStorageMove,
            )
        }
    }
}
