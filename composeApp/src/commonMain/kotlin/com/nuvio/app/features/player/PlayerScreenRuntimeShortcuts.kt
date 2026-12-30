package com.nuvio.app.features.player

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isAltPressed
import androidx.compose.ui.input.key.isCtrlPressed
import androidx.compose.ui.input.key.isMetaPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import com.nuvio.app.features.player.skip.SkipInterval
import com.nuvio.app.features.player.skip.internalSkipAction

private const val VOLUME_STEP = 1f / 15f
private const val VOLUME_AFTER_UNMUTE = 0.3f

/** Listens for the player shortcuts. Must come before the modifier that makes the player focusable. */
@Composable
internal fun PlayerScreenRuntime.playerShortcutKeys(): Modifier {
    val runtime = this
    val keyScope = rememberCoroutineScope()
    val handler = remember(runtime, keyScope) {
        PlayerShortcutKeyHandler(
            scope = keyScope,
            shortcuts = { runtime.playerSettingsUiState.shortcuts },
            isEnabled = { runtime.isShortcutEnabled(it) },
            perform = { runtime.performShortcut(it) },
            startHold = { runtime.activateHoldToSpeed(fromKey = true) },
            endHold = { runtime.deactivateHoldToSpeed() },
        )
    }
    val focusRequester = remember { FocusRequester() }
    // A panel or its text fields may have taken the focus.
    LaunchedEffect(isPanelOpen) {
        if (!isPanelOpen) focusRequester.requestFocus()
    }
    DisposableEffect(handler) {
        onDispose { handler.release() }
    }
    return Modifier
        .onFocusChanged { if (!it.hasFocus) handler.release() }
        .onKeyEvent { handler.onKeyEvent(it) }
        .focusRequester(focusRequester)
}

internal fun PlayerShortcutKeyHandler.onKeyEvent(event: KeyEvent): Boolean {
    val key = PlayerShortcutKeys.idOf(event.key) ?: return false
    return when (event.type) {
        // Combinations belong to the system.
        KeyEventType.KeyDown -> !event.isCtrlPressed && !event.isAltPressed && !event.isMetaPressed && onKeyDown(key)
        KeyEventType.KeyUp -> onKeyUp(key)
        else -> false
    }
}

private fun PlayerScreenRuntime.isShortcutEnabled(action: PlayerShortcutAction): Boolean {
    if (playerControlsLocked) return action == PlayerShortcutAction.LockControls
    return when (action) {
        PlayerShortcutAction.SeekBack,
        PlayerShortcutAction.SeekForward,
        PlayerShortcutAction.HoldSpeed,
        PlayerShortcutAction.PlaybackSpeed,
        -> initialLoadCompleted && errorMessage == null
        else -> true
    }
}

internal fun PlayerScreenRuntime.performShortcut(action: PlayerShortcutAction) {
    when (action) {
        PlayerShortcutAction.PlayPause -> togglePlayback()
        PlayerShortcutAction.HoldSpeed -> Unit
        PlayerShortcutAction.SeekBack -> seekBy(-10_000L)
        PlayerShortcutAction.SeekForward -> seekBy(10_000L)
        PlayerShortcutAction.NextEpisode -> if (nextEpisodeInfo?.hasAired == true && !partyBlocksControl()) playNextEpisode()
        PlayerShortcutAction.SkipSegment -> activeSkipInterval?.let(::skipInterval)
        PlayerShortcutAction.PlaybackSpeed -> cyclePlaybackSpeed()
        PlayerShortcutAction.VolumeUp -> changeVolumeBy(VOLUME_STEP)
        PlayerShortcutAction.VolumeDown -> changeVolumeBy(-VOLUME_STEP)
        PlayerShortcutAction.Mute -> toggleMute()
        PlayerShortcutAction.ToggleSubtitles -> toggleSubtitlesFromControls()
        PlayerShortcutAction.SubtitleMenu -> togglePanel(showSubtitleModal) {
            refreshTracks()
            showSubtitleModal = true
        }
        PlayerShortcutAction.AudioMenu -> togglePanel(showAudioModal) {
            refreshTracks()
            showAudioModal = true
        }
        PlayerShortcutAction.Sources -> togglePanel(showSourcesPanel) { openSourcesPanel() }
        PlayerShortcutAction.Episodes -> if (isSeries) togglePanel(showEpisodesPanel) { openEpisodesPanel() }
        PlayerShortcutAction.ResizeMode -> cycleResizeMode()
        PlayerShortcutAction.LockControls -> if (playerControlsLocked) unlockPlayerControls() else lockPlayerControls()
        PlayerShortcutAction.Close -> when {
            showPartyPanel -> showPartyPanel = false
            isPanelOpen || showChaptersPanel -> closePanels()
            else -> {
                flushWatchProgress()
                args.onBack()
            }
        }
    }
}

private inline fun PlayerScreenRuntime.togglePanel(isOpen: Boolean, open: () -> Unit) {
    closePanels()
    if (!isOpen) open()
}

private fun PlayerScreenRuntime.changeVolumeBy(delta: Float) {
    val controller = gestureController ?: return
    val current = controller.currentVolume()?.fraction ?: return
    controller.setVolume(current + delta)?.let(::showVolumeFeedback)
}

private fun PlayerScreenRuntime.toggleMute() {
    val controller = gestureController ?: return
    val current = controller.currentVolume() ?: return
    val target = if (current.isMuted) volumeBeforeMute ?: VOLUME_AFTER_UNMUTE else 0f
    volumeBeforeMute = current.fraction.takeUnless { current.isMuted }
    controller.setVolume(target)?.let(::showVolumeFeedback)
}

internal fun PlayerScreenRuntime.skipInterval(interval: SkipInterval) {
    val action = interval.internalSkipAction(skipIntervals, playbackSnapshot.durationMs) ?: return
    val durationMs = playbackSnapshot.durationMs
    val requestedMs = if (durationMs > 0L) action.targetMs.coerceAtMost(durationMs - 1) else action.targetMs
    val seekMs = (if (isPartyControlLocked) ownSeekTarget(requestedMs) else requestedMs) ?: return
    playerController?.seekTo(seekMs)
    scheduleProgressSyncAfterSeek(seekMs)
    publishPartyPlayback(positionMs = seekMs)
    skipIntervalDismissed = true
}
