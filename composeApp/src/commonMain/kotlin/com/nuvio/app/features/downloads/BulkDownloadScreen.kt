package com.nuvio.app.features.downloads

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.SwapHoriz
import androidx.compose.material.icons.rounded.Usb
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.nuvio.app.core.i18n.localizedEpisodeTitle
import com.nuvio.app.core.i18n.localizedSeasonEpisodeCode
import com.nuvio.app.core.ui.NuvioBottomSheetActionRow
import com.nuvio.app.core.ui.NuvioBottomSheetDivider
import com.nuvio.app.core.ui.NuvioModalBottomSheet
import com.nuvio.app.core.ui.NuvioScreen
import com.nuvio.app.core.ui.NuvioScreenHeader
import com.nuvio.app.core.ui.NuvioStatusModal
import com.nuvio.app.core.ui.NuvioToastController
import com.nuvio.app.core.ui.dismissNuvioBottomSheet
import com.nuvio.app.core.ui.nuvio
import com.nuvio.app.core.ui.nuvioSafeBottomPadding
import com.nuvio.app.features.player.languageLabelForCode
import com.nuvio.app.features.streams.StreamItem
import kotlinx.coroutines.launch
import nuvio.composeapp.generated.resources.*
import org.jetbrains.compose.resources.getString
import org.jetbrains.compose.resources.stringResource

@Composable
fun BulkDownloadScreen(
    session: BulkDownloadSession,
    onBack: () -> Unit,
    onPlayStream: (episode: BulkEpisodeState, stream: StreamItem) -> Unit,
) {
    val episodes by session.episodes.collectAsStateWithLifecycle()
    val downloads by remember {
        DownloadsRepository.ensureLoaded()
        DownloadsRepository.uiState
    }.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()
    val request = session.request

    LaunchedEffect(session) { session.start() }

    var actionsFor by remember { mutableStateOf<String?>(null) }
    var switchFor by remember { mutableStateOf<String?>(null) }
    val queuing by session.queuing.collectAsStateWithLifecycle()
    var confirmCancelSeries by remember { mutableStateOf(false) }
    /** The videos waiting for the user to decide what to do about space. */
    var spaceFor by remember { mutableStateOf<Set<String>?>(null) }
    var showStorage by remember { mutableStateOf(false) }
    val chosenStorageId by session.chosenStorageId.collectAsStateWithLifecycle()
    val driveState by DownloadsDrive.state.collectAsStateWithLifecycle()
    // Read again each time the sheet closes, as an SD card may have been connected or removed.
    var volumes by remember(driveState, showStorage, downloads.items.size, downloads.storageRevision) {
        mutableStateOf(DownloadsRepository.storageVolumes())
    }
    val settingId = remember(volumes) { DownloadsRepository.selectedStorageVolumeId() }
    val storageId = effectiveStorageId(chosenStorageId, volumes, settingId)
    val storage = volumes.firstOrNull { it.id == storageId }
    val noSmallerMessage = stringResource(Res.string.downloads_space_no_smaller)
    val title by session.title.collectAsStateWithLifecycle()
    val usesOriginalAudio = remember {
        DownloadProfilesRepository.active().usesOriginalAudio()
    }

    val downloadByKey = remember(downloads.items) {
        // While a finished copy is being replaced, the row shows the download that is under way.
        downloads.items.sortedBy { it.status != DownloadStatus.Completed }.associateBy { it.logicalContentKey }
    }
    val selectable = episodes.filter { it.selected != null }
    val ready = selectable.size
    val chosen = selectable.filter { it.included }
    val stillWorking = episodes.any {
        it.status == BulkFetchStatus.Waiting || it.status == BulkFetchStatus.Loading
    }
    val retryable = episodes.count { it.needsRetry }

    val headings = episodes.associate { it.ref.videoId to request.headingOf(it.ref) }

    fun spaceRequests(videoIds: Collection<String>): List<SpaceRequest> = episodes
        .filter { it.ref.videoId in videoIds && it.selected != null }
        // Watching order, specials last.
        .sortedWith(
            compareBy<BulkEpisodeState>(
                { if (it.ref.seasonNumber == 0) Int.MAX_VALUE else it.ref.seasonNumber },
                { it.ref.episodeNumber },
            ),
        )
        .map { SpaceRequest(it.ref.videoId, headings[it.ref.videoId].orEmpty(), it.selected?.behaviorHints?.videoSize) }

    fun queue(videoIds: Collection<String>, targets: Map<String, String>? = null) {
        if (queuing || videoIds.isEmpty()) return
        // A card can be pulled without any of the above changing, so look again.
        volumes = DownloadsRepository.storageVolumes()
        val setting = DownloadsRepository.selectedStorageVolumeId()
        val target = effectiveStorageId(chosenStorageId, volumes, setting)
        if (targets == null && needsSpacePrompt(spaceRequests(videoIds), target)) {
            spaceFor = videoIds.toSet()
            return
        }
        // Without a choice on this page the downloads follow the setting.
        val all = targets ?: videoIds.associateWith { target }
        session.queue(videoIds, if (chosenStorageId == null) all.filterValues { it != setting } else all)
    }

    NuvioScreen {
        stickyHeader {
            NuvioScreenHeader(
                title = request.title,
                onBack = onBack,
                actions = {
                    // Cancelling a whole series makes no sense for a single movie.
                    if (!request.isMovie) {
                        IconButton(onClick = { confirmCancelSeries = true }) {
                            Icon(
                                imageVector = Icons.Rounded.Close,
                                contentDescription = stringResource(Res.string.bulk_download_cancel_series),
                            )
                        }
                    }
                    IconButton(onClick = session::reloadAll) {
                        Icon(
                            imageVector = Icons.Rounded.Refresh,
                            contentDescription = stringResource(Res.string.bulk_download_reload_all),
                        )
                    }
                },
            )
        }

        item {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Column(modifier = Modifier.weight(1f, fill = false), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Text(
                            text = request.scopeLabel,
                            style = MaterialTheme.typography.titleMedium,
                            color = MaterialTheme.colorScheme.onSurface,
                        )
                        Text(
                            text = stringResource(Res.string.bulk_download_summary, ready, episodes.size),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    if (volumes.size > 1 || storage == null || DownloadsDrive.supported) {
                        StoragePill(
                            storage = storage,
                            onClick = { showStorage = true },
                            modifier = Modifier.weight(1f, fill = false).padding(start = 12.dp),
                        )
                    }
                }
                val known = title
                if (usesOriginalAudio && known != null) {
                    Text(
                        text = known.originalLanguage
                            ?.let { stringResource(Res.string.bulk_download_original_language, languageLabelForCode(it)) }
                            ?: stringResource(Res.string.bulk_download_original_language_unknown),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                if (stillWorking) {
                    LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                    OutlinedButton(onClick = session::cancelAllSearches, modifier = Modifier.fillMaxWidth()) {
                        Icon(Icons.Rounded.Close, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(stringResource(Res.string.bulk_download_cancel_search))
                    }
                } else if (retryable > 0) {
                    OutlinedButton(onClick = session::retryUnsuccessful, modifier = Modifier.fillMaxWidth()) {
                        Icon(Icons.Rounded.Refresh, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(stringResource(Res.string.bulk_download_retry_search, retryable))
                    }
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    val allChosen = selectable.isNotEmpty() && selectable.all { it.included }
                    TextButton(
                        enabled = selectable.isNotEmpty(),
                        onClick = { session.setAllIncluded(!allChosen) },
                    ) {
                        Text(
                            stringResource(
                                if (allChosen) Res.string.bulk_download_select_none else Res.string.bulk_download_select_all,
                            ),
                        )
                    }
                    Button(
                        enabled = chosen.isNotEmpty() && !queuing,
                        onClick = { queue(chosen.map { it.ref.videoId }) },
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Download,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp),
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(
                            if (chosen.isEmpty()) {
                                stringResource(Res.string.bulk_download_button_none)
                            } else {
                                stringResource(Res.string.bulk_download_button, chosen.size)
                            },
                        )
                    }
                }
            }
        }

        if (episodes.isEmpty()) {
            item {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 20.dp, vertical = 40.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = stringResource(Res.string.bulk_download_empty),
                        style = MaterialTheme.typography.bodyLarge,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }

        items(items = episodes, key = { it.ref.videoId }) { state ->
            val download = downloadByKey[request.downloadKeyOf(state.ref)]
            BulkEpisodeRow(
                state = state,
                heading = request.headingOf(state.ref),
                download = download,
                onToggleIncluded = { session.setIncluded(state.ref.videoId, !state.included) },
                onClick = {
                    when (state.status) {
                        BulkFetchStatus.Ready -> actionsFor = state.ref.videoId
                        BulkFetchStatus.NoStream,
                        BulkFetchStatus.Failed,
                        BulkFetchStatus.Cancelled,
                        BulkFetchStatus.Skipped,
                        -> session.reload(state.ref.videoId)

                        BulkFetchStatus.Waiting,
                        BulkFetchStatus.Loading,
                        -> Unit
                    }
                },
                onCancelSearch = { session.cancelSearch(state.ref.videoId) },
            )
        }
    }

    spaceFor?.let { videoIds ->
        NotEnoughSpaceSheet(
            requests = spaceRequests(videoIds),
            selectedId = storageId,
            onQueue = { targets ->
                spaceFor = null
                queue(targets.keys, targets)
            },
            onDismiss = { spaceFor = null },
            onChooseSmaller = {
                if (session.chooseSmaller(videoIds) == 0) NuvioToastController.show(noSmallerMessage)
            },
        )
    }

    if (showStorage) {
        ChooseDownloadStorageSheet(
            selectedId = storageId,
            onSelect = session::chooseStorage,
            onDismiss = { showStorage = false },
        )
    }

    if (confirmCancelSeries) {
        NuvioStatusModal(
            title = stringResource(Res.string.bulk_download_cancel_series_title),
            message = stringResource(Res.string.bulk_download_cancel_series_message),
            isVisible = true,
            destructive = true,
            confirmText = stringResource(Res.string.action_yes),
            dismissText = stringResource(Res.string.action_no),
            onConfirm = {
                confirmCancelSeries = false
                val count = DownloadsRepository.cancelUnfinishedDownloads(request.metaId)
                scope.launch {
                    NuvioToastController.show(
                        if (count > 0) getString(Res.string.downloads_cancelled_count, count)
                        else getString(Res.string.downloads_cancel_none),
                    )
                }
            },
            onDismiss = { confirmCancelSeries = false },
        )
    }

    val actionsEpisode = actionsFor?.let { id -> episodes.firstOrNull { it.ref.videoId == id } }
    if (actionsEpisode != null) {
        EpisodeActionsSheet(
            state = actionsEpisode,
            heading = request.headingOf(actionsEpisode.ref),
            onDismiss = { actionsFor = null },
            onPlay = { stream -> onPlayStream(actionsEpisode, stream) },
            onSwitch = { switchFor = actionsEpisode.ref.videoId },
            onReload = { session.reload(actionsEpisode.ref.videoId) },
            onDownloadThis = { queue(listOf(actionsEpisode.ref.videoId)) },
        )
    }

    val switchEpisode = switchFor?.let { id -> episodes.firstOrNull { it.ref.videoId == id } }
    if (switchEpisode != null) {
        StreamSwitchSheet(
            subtitle = request.headingOf(switchEpisode.ref),
            groups = switchEpisode.groups,
            loading = switchEpisode.status == BulkFetchStatus.Loading || switchEpisode.status == BulkFetchStatus.Waiting,
            selected = switchEpisode.selected,
            onDismiss = { switchFor = null },
            onReload = { session.reload(switchEpisode.ref.videoId) },
            onSelect = { stream -> session.select(switchEpisode.ref.videoId, stream) },
            onCancelSearch = { session.cancelSearch(switchEpisode.ref.videoId) },
        )
    }
}

/** Names where the downloads will be saved; null is a chosen drive that is not connected. */
@Composable
private fun StoragePill(storage: DownloadStorageVolume?, onClick: () -> Unit, modifier: Modifier = Modifier) {
    Surface(
        onClick = onClick,
        shape = CircleShape,
        color = MaterialTheme.colorScheme.surfaceContainer,
        contentColor = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = modifier,
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Icon(
                imageVector = storage?.let(::downloadStorageIcon) ?: Icons.Rounded.Usb,
                contentDescription = stringResource(Res.string.bulk_download_storage_title),
                modifier = Modifier.size(16.dp),
            )
            Text(
                text = storage?.let { downloadStorageName(it) } ?: stringResource(Res.string.downloads_storage_drive_missing),
                style = MaterialTheme.typography.labelMedium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.widthIn(max = 160.dp),
            )
        }
    }
}

@Composable
private fun BulkEpisodeRow(
    state: BulkEpisodeState,
    heading: String,
    download: DownloadItem?,
    onToggleIncluded: () -> Unit,
    onClick: () -> Unit,
    onCancelSearch: () -> Unit,
) {
    val stream = state.selected

    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 5.dp)
            .clickable(onClick = onClick),
        shape = MaterialTheme.shapes.medium,
        color = MaterialTheme.colorScheme.surfaceContainer,
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 6.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Checkbox(
                checked = state.included && stream != null,
                enabled = stream != null,
                onCheckedChange = { onToggleIncluded() },
            )
            Column(
                modifier = Modifier
                    .weight(1f)
                    .padding(horizontal = 6.dp),
                verticalArrangement = Arrangement.spacedBy(3.dp),
            ) {
                Text(
                    text = heading,
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                if (stream != null && download == null) {
                    StreamDetailBlock(stream = stream)
                } else {
                    Text(
                        text = rowStatusText(state, download),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                if (download != null && download.status == DownloadStatus.Downloading) {
                    LinearProgressIndicator(
                        progress = { download.progressFraction },
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            }
            if (state.status == BulkFetchStatus.Loading || state.status == BulkFetchStatus.Waiting) {
                Box(contentAlignment = Alignment.Center) {
                    CircularProgressIndicator(modifier = Modifier.size(28.dp), strokeWidth = 2.dp)
                    IconButton(onClick = onCancelSearch) {
                        Icon(
                            imageVector = Icons.Rounded.Close,
                            contentDescription = stringResource(Res.string.bulk_download_cancel_search),
                            modifier = Modifier.size(16.dp),
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun rowStatusText(state: BulkEpisodeState, download: DownloadItem?): String {
    if (download != null) {
        return when (download.status) {
            DownloadStatus.Downloading ->
                stringResource(Res.string.bulk_download_state_downloading, (download.progressFraction * 100).toInt())
            DownloadStatus.Completed -> stringResource(Res.string.bulk_download_state_completed)
            DownloadStatus.Paused -> stringResource(Res.string.bulk_download_state_paused)
            DownloadStatus.Failed -> stringResource(Res.string.bulk_download_state_failed)
        }
    }
    return when (state.status) {
        BulkFetchStatus.Waiting -> stringResource(Res.string.bulk_download_status_waiting)
        BulkFetchStatus.Loading -> stringResource(Res.string.bulk_download_status_loading)
        BulkFetchStatus.NoStream -> stringResource(Res.string.bulk_download_status_no_stream)
        BulkFetchStatus.Failed -> stringResource(Res.string.bulk_download_status_failed)
        BulkFetchStatus.Cancelled -> stringResource(Res.string.bulk_download_status_cancelled)
        BulkFetchStatus.Skipped -> stringResource(Res.string.bulk_download_status_skipped)
        BulkFetchStatus.Ready -> ""
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun EpisodeActionsSheet(
    state: BulkEpisodeState,
    heading: String,
    onDismiss: () -> Unit,
    onPlay: (StreamItem) -> Unit,
    onSwitch: () -> Unit,
    onReload: () -> Unit,
    onDownloadThis: () -> Unit,
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val scope = rememberCoroutineScope()
    val dismiss: () -> Unit = {
        scope.launch { dismissNuvioBottomSheet(sheetState = sheetState, onDismiss = onDismiss) }
    }
    val stream = state.selected

    NuvioModalBottomSheet(onDismissRequest = dismiss, sheetState = sheetState) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(bottom = nuvioSafeBottomPadding(16.dp)),
        ) {
            SheetHeader(
                title = heading,
                subtitle = null,
            )
            if (stream != null) {
                StreamDetailBlock(
                    stream = stream,
                    modifier = Modifier.padding(horizontal = 20.dp, vertical = 4.dp),
                )
            }
            NuvioBottomSheetDivider()
            if (stream != null) {
                NuvioBottomSheetActionRow(
                    icon = Icons.Rounded.PlayArrow,
                    title = stringResource(Res.string.bulk_download_play),
                    onClick = {
                        onPlay(stream)
                        dismiss()
                    },
                )
            }
            NuvioBottomSheetActionRow(
                icon = Icons.Rounded.SwapHoriz,
                title = stringResource(Res.string.bulk_download_switch_stream),
                onClick = {
                    onSwitch()
                    dismiss()
                },
            )
            if (stream != null) {
                NuvioBottomSheetActionRow(
                    icon = Icons.Rounded.Download,
                    title = stringResource(Res.string.bulk_download_download_this),
                    onClick = {
                        onDownloadThis()
                        dismiss()
                    },
                )
            }
            NuvioBottomSheetActionRow(
                icon = Icons.Rounded.Refresh,
                title = stringResource(Res.string.bulk_download_reload_streams),
                onClick = {
                    onReload()
                    dismiss()
                },
            )
        }
    }
}

@Composable
private fun SheetHeader(title: String, subtitle: String?) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 20.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        Text(
            text = title,
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.SemiBold,
            color = MaterialTheme.colorScheme.onSurface,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        if (!subtitle.isNullOrBlank()) {
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

/** What an item is called on the page: the movie's name, or an episode's code and title. */
@Composable
private fun BulkDownloadRequest.headingOf(ref: BulkEpisodeRef): String =
    if (isMovie) {
        ref.title?.takeIf { it.isNotBlank() } ?: title
    } else {
        listOfNotNull(
            localizedSeasonEpisodeCode(ref.seasonNumber, ref.episodeNumber)?.takeIf { it.isNotBlank() },
            localizedEpisodeTitle(ref.title, ref.episodeNumber),
        ).joinToString(" · ")
    }
