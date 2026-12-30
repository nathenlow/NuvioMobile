package com.nuvio.app.features.player

import android.app.Application
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.ui.Modifier
import androidx.compose.ui.hapticfeedback.HapticFeedback
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.withKeyDown
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.test.TestScope
import org.junit.Rule
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

@OptIn(ExperimentalTestApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class PlayerShortcutInputTest {
    @get:Rule
    val compose = createComposeRule()

    private val calls = mutableListOf<String>()
    private val runtime = PlayerScreenRuntime(testPlayerScreenArgs(onBack = { calls += "back" })).apply {
        // Never advanced: keeps feedback timeouts and post-seek progress syncs from running.
        scope = TestScope()
        hapticFeedback = object : HapticFeedback {
            override fun performHapticFeedback(hapticFeedbackType: HapticFeedbackType) = Unit
        }
        playerController = RecordingController(calls)
        initialLoadCompleted = true
        playbackSnapshot = PlayerPlaybackSnapshot(
            isLoading = false,
            isPlaying = true,
            positionMs = 60_000L,
            durationMs = 596_000L,
        )
    }

    @BeforeTest
    fun initialize() {
        PlayerSettingsStorage.initialize(RuntimeEnvironment.getApplication())
        PlayerSettingsRepository.clearLocalState()
    }

    @AfterTest
    fun clearState() = PlayerSettingsRepository.clearLocalState()

    private fun setPlayerContent() = compose.setContent {
        Box(Modifier.size(100.dp).testTag("player").then(runtime.playerShortcutKeys()).focusable())
    }

    private fun press(key: Key, holdMs: Long = 50L) {
        compose.onNodeWithTag("player").performKeyInput { pressKey(key, holdMs) }
        compose.waitForIdle()
    }

    @Test
    fun spacePausesWhenTappedAndSpeedsUpWhileHeld() {
        setPlayerContent()
        press(Key.Spacebar)
        assertEquals(listOf("pause"), calls)
        calls.clear()
        press(Key.Spacebar, holdMs = 1_000L)
        assertEquals(listOf("speed 2.0", "speed 1.0"), calls)
    }

    @Test
    fun changedKeysReplaceTheDefaults() {
        runtime.playerSettingsUiState = runtime.playerSettingsUiState.copy(
            shortcuts = PlayerShortcutSetup(
                universal = PlayerShortcuts()
                    .withKey(PlayerShortcutAction.SeekForward, "num6")
                    .withoutKey(PlayerShortcutAction.SeekForward, "right"),
            ),
        )
        setPlayerContent()
        press(Key.DirectionRight)
        assertTrue(calls.isEmpty())
        press(Key.NumPad6)
        assertEquals(listOf("seekBy 10000"), calls)
    }

    @Test
    fun lockedControlsOnlyAnswerToTheUnlockKey() {
        setPlayerContent()
        press(Key.L)
        assertTrue(runtime.playerControlsLocked)
        press(Key.Spacebar)
        press(Key.Escape)
        assertTrue(calls.isEmpty())
        press(Key.L)
        assertFalse(runtime.playerControlsLocked)
    }

    @Test
    fun menusToggleAndEscapeClosesThemBeforeThePlayer() {
        setPlayerContent()
        press(Key.V)
        assertTrue(runtime.showSubtitleModal)
        press(Key.A)
        assertFalse(runtime.showSubtitleModal)
        assertTrue(runtime.showAudioModal)
        press(Key.Escape)
        assertFalse(runtime.isPanelOpen)
        assertTrue(calls.isEmpty())
        press(Key.Escape)
        assertEquals("back", calls.last())
    }

    @Test
    fun keyCombinationsAreLeftToTheSystem() {
        setPlayerContent()
        compose.onNodeWithTag("player").performKeyInput {
            withKeyDown(Key.CtrlLeft) { pressKey(Key.Spacebar) }
        }
        compose.waitForIdle()
        assertTrue(calls.isEmpty())
    }

    private class RecordingController(private val calls: MutableList<String>) : PlayerEngineController {
        override fun play() { calls += "play" }
        override fun pause() { calls += "pause" }
        override fun seekTo(positionMs: Long) = Unit
        override fun seekBy(offsetMs: Long) { calls += "seekBy $offsetMs" }
        override fun retry() = Unit
        override fun setPlaybackSpeed(speed: Float) { calls += "speed $speed" }
        override fun getAudioTracks(): List<AudioTrack> = emptyList()
        override fun getSubtitleTracks(): List<SubtitleTrack> = emptyList()
        override fun applyAudioLanguagePreferences(languages: List<String>) = Unit
        override fun selectAudioTrack(index: Int) = Unit
        override fun selectSubtitleTrack(index: Int) = Unit
        override fun setSubtitleUri(url: String) = Unit
        override fun clearExternalSubtitle() = Unit
        override fun clearExternalSubtitleAndSelect(trackIndex: Int) = Unit
    }

    private fun testPlayerScreenArgs(onBack: () -> Unit) = PlayerScreenArgs(
        profileId = 1,
        title = "Title",
        sourceUrl = "https://example.com/video.mp4",
        sourceAudioUrl = null,
        sourceHeaders = emptyMap(),
        sourceResponseHeaders = emptyMap(),
        streamType = null,
        providerName = "Provider",
        streamTitle = "Source",
        streamSubtitle = null,
        initialBingeGroup = null,
        pauseDescription = null,
        onBack = onBack,
        onOpenInExternalPlayer = null,
        onOpenExternalUrl = null,
        modifier = Modifier,
        logo = null,
        poster = null,
        background = null,
        seasonNumber = null,
        episodeNumber = null,
        episodeTitle = null,
        episodeThumbnail = null,
        contentType = "movie",
        videoId = "tt1234567",
        parentMetaId = "tt1234567",
        parentMetaType = "movie",
        providerAddonId = null,
        torrentInfoHash = null,
        torrentFileIdx = null,
        torrentFilename = null,
        torrentTrackers = emptyList(),
        initialPositionMs = 0L,
        initialProgressFraction = null,
    )
}
