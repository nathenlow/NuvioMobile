package com.nuvio.app.features.player

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import androidx.compose.foundation.interaction.DragInteraction
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.nuvio.app.features.debrid.DebridSettingsRepository
import com.nuvio.app.features.downloads.DownloadItem
import com.nuvio.app.features.downloads.DownloadStatus
import com.nuvio.app.features.streams.matchesDownload
import com.nuvio.app.features.streams.rememberDownloadedFileStream
import com.nuvio.app.features.streams.LocalStreamSizeLabelFormat
import com.nuvio.app.features.streams.StreamBadgeSettingsRepository
import com.nuvio.app.features.streams.StreamCard
import com.nuvio.app.features.streams.StreamCardSkeleton
import com.nuvio.app.features.streams.StreamItem
import com.nuvio.app.features.streams.StreamsUiState
import com.nuvio.app.features.streams.isSelectableForPlayback
import com.nuvio.app.features.streams.rememberStreamSizeLabelFormat
import nuvio.composeapp.generated.resources.Res
import nuvio.composeapp.generated.resources.compose_player_no_streams_found
import nuvio.composeapp.generated.resources.streams_downloaded_label
import nuvio.composeapp.generated.resources.streams_downloading_label
import org.jetbrains.compose.resources.stringResource

@Composable
internal fun PlayerStreamList(
    streamsUiState: StreamsUiState,
    onStreamSelected: (StreamItem) -> Unit,
    modifier: Modifier = Modifier,
    contentPadding: PaddingValues = PaddingValues(
        start = 8.dp,
        top = 14.dp,
        end = 8.dp,
        bottom = 8.dp,
    ),
    currentStream: PlayerCurrentStream? = null,
    currentLabel: String? = null,
    downloadedItem: DownloadItem? = null,
) {
    val debridSettings by remember {
        DebridSettingsRepository.ensureLoaded()
        DebridSettingsRepository.uiState
    }.collectAsStateWithLifecycle()
    val streamBadgeSettings by remember {
        StreamBadgeSettingsRepository.ensureLoaded()
        StreamBadgeSettingsRepository.uiState
    }.collectAsStateWithLifecycle()
    val allStreams = streamsUiState.allStreams
    val downloadedFile = rememberDownloadedFileStream(downloadedItem)
    val downloadedStream = downloadedFile ?: remember(allStreams, downloadedItem) {
        downloadedItem?.let { item -> allStreams.firstOrNull { it.matchesDownload(item) } }
    }
    // The saved file is listed first as the Downloaded add-on; without it, the stream it was
    // downloaded from goes first.
    val streams = remember(allStreams, downloadedItem, downloadedFile) {
        val match = downloadedItem?.let { item -> allStreams.firstOrNull { it.matchesDownload(item) } }
        when {
            downloadedFile != null -> listOf(downloadedFile) + allStreams.filterNot { it === match }
            match == null -> allStreams
            else -> listOf(match) + allStreams.filterNot { it === match }
        }
    }
    val downloadedLabel = if (downloadedItem?.status == DownloadStatus.Completed) {
        stringResource(Res.string.streams_downloaded_label)
    } else {
        stringResource(Res.string.streams_downloading_label)
    }
    val visibleGroups = streamsUiState.filteredGroups
    val listState = rememberLazyListState()
    var userScrolledList by remember { mutableStateOf(false) }
    var scrolledToCurrent by remember { mutableStateOf(false) }
    LaunchedEffect(listState) {
        listState.interactionSource.interactions.collect { interaction ->
            if (interaction is DragInteraction.Start) userScrolledList = true
        }
    }
    // As on TV, picking another addon filter starts at the top of its results.
    var shownFilter by remember { mutableStateOf(streamsUiState.selectedFilter) }
    LaunchedEffect(streamsUiState.selectedFilter) {
        if (streamsUiState.selectedFilter == shownFilter) return@LaunchedEffect
        shownFilter = streamsUiState.selectedFilter
        scrolledToCurrent = true
        listState.scrollToItem(0)
    }

    when {
        streams.isEmpty() && streamsUiState.isAnyLoading -> {
            Column(
                modifier = modifier.padding(contentPadding),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                repeat(4) {
                    StreamCardSkeleton()
                }
            }
        }

        streams.isEmpty() -> {
            val error = visibleGroups.firstOrNull { it.error != null }?.error
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(vertical = 24.dp),
                contentAlignment = Alignment.CenterStart,
            ) {
                Text(
                    text = error ?: stringResource(Res.string.compose_player_no_streams_found),
                    color = Color.White.copy(alpha = if (error == null) 0.7f else 0.85f),
                    style = MaterialTheme.typography.bodyLarge,
                )
            }
        }

        else -> {
            val streamKeys = remember(streams) { streams.stablePlayerKeys() }
            val currentStreamIndex = remember(streams, currentStream) {
                streams.currentPlayerStreamIndex(currentStream)
            }
            // The list opens on the stream playing now. Results keep arriving, so it may show up
            // after others; it is scrolled to then, unless the user has scrolled already.
            LaunchedEffect(currentStreamIndex) {
                if (currentStreamIndex < 0 || scrolledToCurrent || userScrolledList) return@LaunchedEffect
                scrolledToCurrent = true
                listState.scrollToItem(currentStreamIndex)
            }
            // A torrent has a link of its own kind, not a saved file's.
            val playingSavedFile = downloadedItem != null &&
                currentStream?.infoHash.isNullOrBlank() &&
                currentStream?.url?.let { it.isNotBlank() && !it.startsWith("http", ignoreCase = true) } == true
            val formatStreamSize = rememberStreamSizeLabelFormat()
            CompositionLocalProvider(LocalStreamSizeLabelFormat provides formatStreamSize) {
            LazyColumn(
                state = listState,
                modifier = modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(8.dp),
                contentPadding = contentPadding,
            ) {
                itemsIndexed(
                    items = streams,
                    key = { index, _ -> streamKeys[index] },
                ) { index, stream ->
                    val isDownloaded = stream === downloadedStream
                    // Playing the saved file shows no stream link, so it counts as playing the
                    // downloaded stream.
                    val isPlaying = index == currentStreamIndex || (isDownloaded && playingSavedFile)
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        // The saved file and each add-on's streams are told apart by a heading.
                        if (index == 0 || streams[index - 1].addonName != stream.addonName) {
                            Text(
                                text = stream.addonName,
                                modifier = Modifier.padding(start = 4.dp, top = if (index == 0) 0.dp else 8.dp),
                                style = MaterialTheme.typography.bodyMedium.copy(
                                    fontSize = 14.sp,
                                    fontWeight = FontWeight.Bold,
                                ),
                                color = Color.White.copy(alpha = 0.9f),
                            )
                        }
                        StreamCard(
                            stream = stream,
                            enabled = stream.isSelectableForPlayback(debridSettings.canResolvePlayableLinks),
                            appendInstantServiceToDefaultName = debridSettings.canResolvePlayableLinks &&
                                !debridSettings.hasCustomStreamFormatting,
                            showFileSizeBadges = streamBadgeSettings.showFileSizeBadges,
                            showAddonLogo = streamBadgeSettings.showAddonLogo,
                            badgePlacement = streamBadgeSettings.badgePlacement,
                            isCurrent = isPlaying || isDownloaded,
                            currentLabel = when {
                                isPlaying -> currentLabel
                                else -> downloadedLabel
                            },
                            secondaryLabel = if (isPlaying && isDownloaded) downloadedLabel else null,
                            onClick = { onStreamSelected(stream) },
                        )
                    }
                }
                if (streamsUiState.isAnyLoading) {
                    item {
                        StreamCardSkeleton()
                    }
                }
            }
            }
        }
    }
}
