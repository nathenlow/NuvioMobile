package com.nuvio.app.features.downloads

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Smartphone
import androidx.compose.material.icons.rounded.Usb
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.rememberCoroutineScope
import com.nuvio.app.core.ui.NuvioBottomSheetActionRow
import com.nuvio.app.core.ui.NuvioModalBottomSheet
import com.nuvio.app.core.ui.NuvioStatusModal
import com.nuvio.app.core.ui.dismissNuvioBottomSheet
import kotlinx.coroutines.launch
import nuvio.composeapp.generated.resources.*
import org.jetbrains.compose.resources.stringResource

/** Finished downloads the user asked to move to a drive, or back to the device. */
internal data class DownloadMove(val ids: Set<String>, val toDrive: Boolean, val wholeSeries: Boolean = false)

/** The moves these downloads allow while a drive is plugged in. */
internal fun downloadMoves(items: List<DownloadItem>, driveConnected: Boolean, wholeSeries: Boolean): List<DownloadMove> {
    if (!driveConnected) return emptyList()
    return items.filter { it.status == DownloadStatus.Completed }
        .groupBy { it.driveId == null }
        .map { (onDevice, group) -> DownloadMove(group.mapTo(hashSetOf()) { it.id }, toDrive = onDevice, wholeSeries) }
        .sortedByDescending { it.toDrive }
}

@Composable
internal fun DownloadMoveRow(move: DownloadMove, onClick: () -> Unit) {
    NuvioBottomSheetActionRow(
        icon = if (move.toDrive) Icons.Rounded.Usb else Icons.Rounded.Smartphone,
        title = when {
            move.wholeSeries && move.toDrive -> stringResource(Res.string.downloads_move_series_to_drive, move.ids.size)
            move.wholeSeries -> stringResource(Res.string.downloads_move_series_to_device, move.ids.size)
            move.toDrive -> stringResource(Res.string.downloads_move_to_drive)
            else -> stringResource(Res.string.downloads_move_to_device)
        },
        onClick = onClick,
    )
}

/** Opened by holding a show in the download library. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun MoveShowSheet(moves: List<DownloadMove>, onMove: (DownloadMove) -> Unit, onDismiss: () -> Unit) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val scope = rememberCoroutineScope()
    val dismiss: () -> Unit = {
        scope.launch { dismissNuvioBottomSheet(sheetState = sheetState, onDismiss = onDismiss) }
    }
    NuvioModalBottomSheet(onDismissRequest = dismiss, sheetState = sheetState) {
        moves.forEach { move -> DownloadMoveRow(move) { onMove(move) } }
    }
}

@Composable
internal fun ConfirmDownloadMove(move: DownloadMove, onDismiss: () -> Unit) {
    val items = DownloadsRepository.uiState.value.items.filter { it.id in move.ids }
    val selected = DownloadsRepository.selectedStorageVolumeId()
    // The chosen storage when it is the right kind, otherwise the first of that kind.
    val volumes = DownloadsRepository.storageVolumes().filter { isDriveVolumeId(it.id) == move.toDrive }
    val target = volumes.firstOrNull { it.id == selected }
        ?: volumes.firstOrNull { it.id == "internal" }
        ?: volumes.firstOrNull()
        ?: return
    NuvioStatusModal(
        title = stringResource(if (move.toDrive) Res.string.downloads_move_to_drive else Res.string.downloads_move_to_device),
        message = stringResource(
            if (move.toDrive) Res.string.downloads_move_to_drive_message else Res.string.downloads_move_to_device_message,
            items.size,
            formatStorageBytes(items.sumOf { it.sizeOnDiskBytes }),
        ),
        isVisible = true,
        confirmText = stringResource(Res.string.downloads_storage_move_confirm),
        dismissText = stringResource(Res.string.action_cancel),
        onConfirm = {
            onDismiss()
            startStorageMove(target, move.ids)
        },
        onDismiss = onDismiss,
    )
}
