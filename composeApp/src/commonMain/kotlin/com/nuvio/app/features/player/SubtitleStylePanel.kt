package com.nuvio.app.features.player

import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Remove
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.nuvio.app.core.ui.nuvio
import nuvio.composeapp.generated.resources.Res
import nuvio.composeapp.generated.resources.compose_player_auto_sync
import nuvio.composeapp.generated.resources.compose_player_browse_back
import nuvio.composeapp.generated.resources.compose_player_browse_hint
import nuvio.composeapp.generated.resources.compose_player_capture_line
import nuvio.composeapp.generated.resources.compose_player_collapse_lines
import nuvio.composeapp.generated.resources.compose_player_expand_lines
import nuvio.composeapp.generated.resources.compose_player_loading_lines
import nuvio.composeapp.generated.resources.compose_player_nudge_hint
import nuvio.composeapp.generated.resources.compose_player_no_subtitle_lines_found
import nuvio.composeapp.generated.resources.compose_player_reload
import nuvio.composeapp.generated.resources.compose_player_reset
import nuvio.composeapp.generated.resources.compose_player_select_addon_subtitle_first
import nuvio.composeapp.generated.resources.compose_player_style
import nuvio.composeapp.generated.resources.compose_player_subtitle_delay
import nuvio.composeapp.generated.resources.subtitle_reset_appearance
import org.jetbrains.compose.resources.stringResource
import kotlin.math.abs
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive

private const val STEPPER_HOLD_START_MS = 500L
private const val STEPPER_HOLD_REPEAT_MS = 100L

private fun subtitleHoldStepMs(heldMs: Long): Int = when {
    heldMs >= 6_000L -> 1_000
    heldMs >= 4_000L -> 500
    heldMs >= 2_000L -> 250
    else -> SUBTITLE_DELAY_STEP_MS
}

@Composable
fun SubtitleStylePanel(
    style: SubtitleStyleState,
    subtitleDelayMs: Int,
    selectedAddonSubtitle: AddonSubtitle?,
    subtitleAutoSyncState: SubtitleAutoSyncUiState,
    isCompact: Boolean,
    showHeader: Boolean = true,
    onStyleChanged: (SubtitleStyleState) -> Unit,
    onSubtitleDelayChanged: (Int) -> Unit,
    onSubtitleDelayReset: () -> Unit,
    onAutoSyncCapture: () -> Unit,
    onAutoSyncCueSelected: (SubtitleSyncCue) -> Unit,
    onAutoSyncReload: () -> Unit,
    onAutoSyncNudge: (Int) -> Unit = {},
    supportsAssStyleCustomization: Boolean = false,
) {
    val sectionGap = if (isCompact) 12.dp else 16.dp

    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(sectionGap),
    ) {
        if (showHeader) {
            Text(
                text = stringResource(Res.string.compose_player_style),
                color = Color.White,
                style = MaterialTheme.typography.titleMedium,
            )
        }

        SubtitleStyleSection(title = stringResource(Res.string.compose_player_subtitle_delay)) {
            SubtitleStyleStepper(
                value = formatSubtitleDelay(subtitleDelayMs),
                onDecrease = {
                    onSubtitleDelayChanged(
                        (subtitleDelayMs - SUBTITLE_DELAY_STEP_MS).coerceAtLeast(SUBTITLE_DELAY_MIN_MS),
                    )
                },
                onIncrease = {
                    onSubtitleDelayChanged(
                        (subtitleDelayMs + SUBTITLE_DELAY_STEP_MS).coerceAtMost(SUBTITLE_DELAY_MAX_MS),
                    )
                },
                // Holding repeats, and steps bigger the longer it is held, so a minute is reachable.
                onDecreaseHold = { heldMs ->
                    onSubtitleDelayChanged(
                        (subtitleDelayMs - subtitleHoldStepMs(heldMs)).coerceAtLeast(SUBTITLE_DELAY_MIN_MS),
                    )
                },
                onIncreaseHold = { heldMs ->
                    onSubtitleDelayChanged(
                        (subtitleDelayMs + subtitleHoldStepMs(heldMs)).coerceAtMost(SUBTITLE_DELAY_MAX_MS),
                    )
                },
            )
            SubtitleTextAction(
                label = stringResource(Res.string.compose_player_reset),
                onClick = onSubtitleDelayReset,
            )
        }

        SubtitleAppearanceControls(
            style = style,
            spacing = sectionGap,
            supportsAssStyleCustomization = supportsAssStyleCustomization,
            onStyleChanged = onStyleChanged,
        )

        SubtitleAutoSyncSection(
            selectedAddonSubtitle = selectedAddonSubtitle,
            state = subtitleAutoSyncState,
            onCapture = onAutoSyncCapture,
            onCueSelected = onAutoSyncCueSelected,
            onReload = onAutoSyncReload,
            onNudge = onAutoSyncNudge,
        )

        Text(
            text = stringResource(Res.string.subtitle_reset_appearance),
            modifier = Modifier.clip(RoundedCornerShape(12.dp))
                .clickable { onStyleChanged(style.resetAppearance()) }
                .padding(horizontal = 12.dp, vertical = 10.dp),
            color = Color.White,
            style = MaterialTheme.typography.bodyMedium,
        )
    }
}

@Composable
internal fun SubtitleStyleSection(
    title: String,
    content: @Composable ColumnScope.() -> Unit,
) {
    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Text(
            text = title,
            color = Color.White,
            style = MaterialTheme.typography.bodyMedium,
        )
        content()
    }
}

/**
 * [onDecreaseHold] and [onIncreaseHold], when set, repeat while the button is held and get how
 * long it has been held; releasing after a repeat does not add a tap.
 */
@Composable
internal fun SubtitleStyleStepper(
    value: String,
    onDecrease: () -> Unit,
    onIncrease: () -> Unit,
    valueWidth: Dp = 84.dp,
    enabled: Boolean = true,
    onDecreaseHold: ((heldMs: Long) -> Unit)? = null,
    onIncreaseHold: ((heldMs: Long) -> Unit)? = null,
) {
    Row(
        modifier = Modifier.alpha(if (enabled) 1f else 0.42f),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        SubtitleStepperButton(
            icon = Icons.Rounded.Remove,
            onClick = onDecrease,
            enabled = enabled,
            onHold = onDecreaseHold,
        )
        Box(
            modifier = Modifier
                .widthIn(min = valueWidth)
                .clip(RoundedCornerShape(12.dp))
                .background(Color.White.copy(alpha = 0.06f))
                .padding(horizontal = 12.dp, vertical = 10.dp),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                text = value,
                color = Color.White,
                style = MaterialTheme.typography.bodyMedium,
            )
        }
        SubtitleStepperButton(
            icon = Icons.Rounded.Add,
            onClick = onIncrease,
            enabled = enabled,
            onHold = onIncreaseHold,
        )
    }
}

@Composable
private fun SubtitleStepperButton(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    onClick: () -> Unit,
    enabled: Boolean,
    onHold: ((heldMs: Long) -> Unit)? = null,
) {
    val interactionSource = remember { MutableInteractionSource() }
    // True while a hold is repeating, so the release that ends it is not also counted as a tap.
    // The click runs before the release recomposes and cancels the hold, which clears it.
    val holdRepeated = remember { BooleanArray(1) }
    if (onHold != null) {
        val isPressed by interactionSource.collectIsPressedAsState()
        val latestOnHold by rememberUpdatedState(onHold)
        LaunchedEffect(isPressed, enabled) {
            if (!isPressed || !enabled) return@LaunchedEffect
            try {
                delay(STEPPER_HOLD_START_MS)
                var heldMs = STEPPER_HOLD_START_MS
                while (isActive) {
                    holdRepeated[0] = true
                    latestOnHold(heldMs)
                    delay(STEPPER_HOLD_REPEAT_MS)
                    heldMs += STEPPER_HOLD_REPEAT_MS
                }
            } finally {
                holdRepeated[0] = false
            }
        }
    }

    Box(
        modifier = Modifier
            .size(40.dp)
            .clip(RoundedCornerShape(12.dp))
            .background(Color.White.copy(alpha = 0.08f))
            .clickable(
                interactionSource = interactionSource,
                indication = LocalIndication.current,
                enabled = enabled,
            ) {
                if (holdRepeated[0]) holdRepeated[0] = false else onClick()
            },
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = Color.White,
            modifier = Modifier.size(20.dp),
        )
    }
}

@Composable
private fun SubtitleAutoSyncSection(
    selectedAddonSubtitle: AddonSubtitle?,
    state: SubtitleAutoSyncUiState,
    onCapture: () -> Unit,
    onCueSelected: (SubtitleSyncCue) -> Unit,
    onReload: () -> Unit,
    onNudge: (Int) -> Unit,
) {
    val tokens = MaterialTheme.nuvio
    val capturedPositionMs = state.capturedPositionMs
    // Moves the window of lines away from the captured moment, for subtitles that are minutes off.
    var browseOffsetMs by remember(capturedPositionMs) { mutableStateOf(0L) }
    var expanded by remember(capturedPositionMs) { mutableStateOf(false) }
    val centerMs = ((capturedPositionMs ?: 0L) + browseOffsetMs).coerceAtLeast(0L)
    val sortedCues = remember(state.cues) { state.cues.sortedBy { it.startTimeMs } }
    val nearestCues = if (capturedPositionMs == null) {
        emptyList()
    } else {
        sortedCues.sortedBy { abs(it.startTimeMs - centerMs) }.take(5).sortedBy { it.startTimeMs }
    }

    SubtitleStyleSection(title = stringResource(Res.string.compose_player_auto_sync)) {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            SubtitleTextAction(
                label = stringResource(Res.string.compose_player_reload),
                enabled = selectedAddonSubtitle != null,
                onClick = onReload,
            )
            SubtitleTextAction(
                label = stringResource(Res.string.compose_player_capture_line),
                enabled = selectedAddonSubtitle != null,
                onClick = onCapture,
            )
            if (capturedPositionMs != null && sortedCues.isNotEmpty()) {
                SubtitleTextAction(
                    label = stringResource(
                        if (expanded) Res.string.compose_player_collapse_lines else Res.string.compose_player_expand_lines,
                    ),
                    onClick = { expanded = !expanded },
                )
            }
        }

        if (selectedAddonSubtitle != null) {
            // Moves the whole subtitle by minutes, and audio sync then fine-tunes from there. For a
            // subtitle that is further off than audio sync looks (about a minute).
            SubtitleHelperText(stringResource(Res.string.compose_player_nudge_hint))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                SubtitleTextAction(label = "-5m", onClick = { onNudge(-300_000) })
                SubtitleTextAction(label = "-1m", onClick = { onNudge(-60_000) })
                SubtitleTextAction(label = "+1m", onClick = { onNudge(60_000) })
                SubtitleTextAction(label = "+5m", onClick = { onNudge(300_000) })
            }
        }

        when {
            selectedAddonSubtitle == null -> {
                SubtitleHelperText(stringResource(Res.string.compose_player_select_addon_subtitle_first))
            }

            state.isLoading -> {
                SubtitleHelperText(stringResource(Res.string.compose_player_loading_lines))
            }

            state.errorMessage != null -> {
                Text(
                    text = state.errorMessage,
                    color = tokens.colors.danger,
                    style = MaterialTheme.typography.bodySmall,
                )
            }

            capturedPositionMs != null && sortedCues.isEmpty() -> {
                SubtitleHelperText(stringResource(Res.string.compose_player_no_subtitle_lines_found))
            }
        }

        if (capturedPositionMs != null && sortedCues.isNotEmpty()) {
            SubtitleHelperText(stringResource(Res.string.compose_player_browse_hint))
            SubtitleStyleStepper(
                value = formatCueTimestamp(centerMs),
                valueWidth = 72.dp,
                onDecrease = { browseOffsetMs -= 10_000L },
                onIncrease = { browseOffsetMs += 10_000L },
                // Holding steps by a minute, then faster.
                onDecreaseHold = { heldMs -> browseOffsetMs -= if (heldMs >= 3_000L) 300_000L else 60_000L },
                onIncreaseHold = { heldMs -> browseOffsetMs += if (heldMs >= 3_000L) 300_000L else 60_000L },
            )
            if (browseOffsetMs != 0L) {
                SubtitleTextAction(
                    label = stringResource(Res.string.compose_player_browse_back),
                    onClick = { browseOffsetMs = 0L },
                )
            }
        }

        if (expanded && capturedPositionMs != null) {
            val nearestIndex = remember(sortedCues, centerMs) {
                sortedCues.indices.minByOrNull { abs(sortedCues[it].startTimeMs - centerMs) } ?: 0
            }
            val listState = rememberLazyListState()
            LaunchedEffect(nearestIndex) {
                listState.scrollToItem((nearestIndex - 2).coerceAtLeast(0))
            }
            LazyColumn(
                state = listState,
                modifier = Modifier.fillMaxWidth().height(260.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                items(sortedCues.size) { index ->
                    SubtitleCueRow(sortedCues[index], highlighted = index == nearestIndex, onClick = onCueSelected)
                }
            }
        } else {
            nearestCues.forEach { cue -> SubtitleCueRow(cue, highlighted = false, onClick = onCueSelected) }
        }
    }
}

@Composable
private fun SubtitleCueRow(cue: SubtitleSyncCue, highlighted: Boolean, onClick: (SubtitleSyncCue) -> Unit) {
    val tokens = MaterialTheme.nuvio
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(8.dp))
            .background(Color.White.copy(alpha = if (highlighted) 0.16f else 0.06f))
            .clickable { onClick(cue) }
            .padding(horizontal = 10.dp, vertical = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.Top,
    ) {
        Text(
            text = formatCueTimestamp(cue.startTimeMs),
            color = tokens.colors.accent,
            style = MaterialTheme.typography.labelSmall,
            fontWeight = FontWeight.SemiBold,
        )
        Text(
            text = cue.text,
            modifier = Modifier.weight(1f),
            color = Color.White,
            style = MaterialTheme.typography.bodySmall,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
internal fun SubtitleTextAction(
    label: String,
    onClick: () -> Unit,
    enabled: Boolean = true,
) {
    val tokens = MaterialTheme.nuvio

    Box(
        modifier = Modifier
            .alpha(if (enabled) 1f else tokens.opacity.disabled)
            .clip(RoundedCornerShape(12.dp))
            .background(Color.White.copy(alpha = 0.08f))
            .clickable(enabled = enabled, onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 10.dp),
    ) {
        Text(
            text = label,
            color = Color.White,
            style = MaterialTheme.typography.labelLarge,
        )
    }
}

@Composable
private fun SubtitleHelperText(text: String) {
    Text(
        text = text,
        color = Color.White.copy(alpha = 0.7f),
        style = MaterialTheme.typography.bodySmall,
    )
}

private fun formatSubtitleDelay(delayMs: Int): String {
    val sign = if (delayMs >= 0) "+" else "-"
    val absoluteMs = abs(delayMs)
    val seconds = absoluteMs / 1000
    val millis = absoluteMs % 1000
    return "$sign$seconds.${millis.toString().padStart(3, '0')}s"
}

private fun formatCueTimestamp(timeMs: Long): String {
    val totalSeconds = (timeMs / 1000L).coerceAtLeast(0L)
    val minutes = totalSeconds / 60L
    val seconds = totalSeconds % 60L
    return "$minutes:${seconds.toString().padStart(2, '0')}"
}
