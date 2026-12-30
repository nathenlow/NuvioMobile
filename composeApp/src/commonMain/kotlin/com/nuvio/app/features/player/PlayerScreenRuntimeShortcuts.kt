package com.nuvio.app.features.player

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import com.nuvio.app.features.player.skip.SkipInterval
import com.nuvio.app.features.player.skip.internalSkipAction
import kotlinx.coroutines.launch
import nuvio.composeapp.generated.resources.*
import org.jetbrains.compose.resources.getString

private const val VOLUME_STEP = 1f / 15f
private const val VOLUME_AFTER_UNMUTE = 0.3f

/** Makes the player focusable and listens for its shortcuts. */
@Composable
internal fun PlayerScreenRuntime.playerShortcutKeys(): Modifier {
    val runtime = this
    val keyScope = rememberCoroutineScope()
    val handler = remember(runtime, keyScope) {
        PlayerShortcutKeyHandler(
            scope = keyScope,
            shortcuts = { runtime.playerSettingsUiState.shortcuts.shortcutsFor(it) },
            isEnabled = { runtime.isShortcutEnabled(it) },
            perform = { action, deviceId -> runtime.performShortcut(action, deviceId) },
            startHold = { runtime.activateHoldToSpeed(fromKey = true) },
            endHold = { runtime.deactivateHoldToSpeed(fromKey = true) },
        )
    }
    // Remembers devices, so that they can get a profile when they are not connected.
    val connectedDevices = rememberConnectedShortcutDevices()
    LaunchedEffect(connectedDevices) { PlayerSettingsRepository.rememberShortcutDevices(connectedDevices) }
    GamepadButtons(onCancel = handler::release) { device, key, pressed ->
        when {
            !pressed -> handler.onKeyUp(key, device.id)
            // These buttons do not go through the focus, so a dialog cannot keep them.
            !isPlayerDialogOpen -> handler.onKeyDown(key, device.id, platformRepeats = false)
        }
    }
    // An open menu or dialog, or the watch party chat, may need the focus.
    val takesKeys = !isMenuOpen && !showChaptersPanel && !isPanelFocused && !isPlayerDialogOpen
    ReceiveKeyPresses(active = takesKeys)
    DisposableEffect(handler) {
        onDispose { handler.release() }
    }
    return Modifier
        .onFocusChanged { if (!it.hasFocus) handler.release() }
        .onKeyEvent { event ->
            event.shortcutDevice()?.let { PlayerSettingsRepository.rememberShortcutDevices(listOf(it)) }
            handler.onKeyEvent(event)
        }
        .keepsKeyboardFocus(active = takesKeys)
}

private val PlayerScreenRuntime.isPlayerDialogOpen: Boolean
    get() = showSubmitIntroModal || showSwitchEngineConfirm || pendingP2pSwitch != null

internal fun PlayerShortcutKeyHandler.onKeyEvent(event: KeyEvent): Boolean {
    if (event.repeatsGamepadButton()) return true
    val key = PlayerShortcutKeys.idOf(event.key) ?: return false
    val deviceId = event.shortcutDevice()?.id
    if (event.isCancelled()) {
        release()
        return true
    }
    // A key that went down before the player listened, or as a combination of the system.
    if (event.isRepeat() && !isDown(key, deviceId)) return PlayerShortcutKeys.isGamepadButton(key)
    return when (event.type) {
        KeyEventType.KeyDown -> onKeyDown(key, deviceId, PlayerShortcutKeys.modifiersOf(event))
        KeyEventType.KeyUp -> onKeyUp(key, deviceId)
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
        PlayerShortcutAction.SkipSegment,
        -> initialLoadCompleted && errorMessage == null
        else -> true
    }
}

internal fun PlayerScreenRuntime.performShortcut(action: PlayerShortcutAction, deviceId: String? = null) {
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
        PlayerShortcutAction.SwitchProfile -> switchShortcutProfile(deviceId)
        PlayerShortcutAction.Close -> when {
            isMenuOpen || showChaptersPanel -> closePanels()
            showPartyPanel -> showPartyPanel = false
            else -> {
                flushWatchProgress()
                args.onBack()
            }
        }
    }
}

private fun PlayerScreenRuntime.switchShortcutProfile(deviceId: String?) {
    var switched: PlayerShortcutSetup? = null
    PlayerSettingsRepository.updateShortcuts { latest ->
        switched = latest.switchProfile(deviceId)
        switched ?: latest
    }
    val setup = switched ?: return
    val name = setup.device(deviceId)?.let(setup::activeProfile)?.name
    scope.launch {
        showGestureMessage(
            getString(Res.string.player_shortcut_profile_active, name ?: getString(Res.string.player_shortcut_profile_universal)),
        )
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
