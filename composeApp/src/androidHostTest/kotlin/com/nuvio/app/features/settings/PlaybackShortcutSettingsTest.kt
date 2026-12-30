package com.nuvio.app.features.settings

import android.app.Application
import android.content.Context
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.isFocused
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.pressKey
import com.nuvio.app.core.ui.NuvioTheme
import com.nuvio.app.features.player.PlayerSettingsRepository
import com.nuvio.app.features.player.PlayerSettingsStorage
import com.nuvio.app.features.player.PlayerShortcutAction
import com.nuvio.app.features.player.PlayerShortcuts
import org.junit.Rule
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals

@OptIn(ExperimentalTestApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "w411dp-h891dp")
class PlaybackShortcutSettingsTest {
    @get:Rule
    val compose = createComposeRule()

    @BeforeTest
    fun initialize() {
        val context = RuntimeEnvironment.getApplication()
        context.getSharedPreferences("nuvio_player_settings", Context.MODE_PRIVATE).edit().clear().commit()
        PlayerSettingsStorage.initialize(context)
        PlayerSettingsRepository.clearLocalState()
        ThemeSettingsStorage.initialize(context)
        ThemeSettingsRepository.clearLocalState()
        ThemeSettingsRepository.ensureLoaded()
    }

    @AfterTest
    fun clearState() {
        PlayerSettingsRepository.clearLocalState()
        ThemeSettingsRepository.clearLocalState()
    }

    @Test
    fun pressedKeysAreAddedMovedSavedAndReset() {
        compose.setContent {
            val settings by PlayerSettingsRepository.uiState.collectAsState()
            NuvioTheme {
                LazyColumn(Modifier.fillMaxSize()) {
                    item { PlaybackShortcutSettings(isTablet = false, shortcuts = settings.shortcuts) }
                }
            }
        }
        compose.onNodeWithText("Next episode").performScrollTo().performClick()
        press(Key.NumPad6)
        press(Key.Spacebar)
        press(Key.Escape)
        compose.onNodeWithText("Esc no longer controls “Close player”.").assertIsDisplayed()
        assertEquals(listOf("n", "num6", "space", "escape"), saved().keysFor(PlayerShortcutAction.NextEpisode))
        assertEquals(emptyList(), saved().keysFor(PlayerShortcutAction.PlayPause))

        compose.onNodeWithContentDescription("Remove N").performClick()
        assertEquals(listOf("num6", "space", "escape"), saved().keysFor(PlayerShortcutAction.NextEpisode))
        compose.onNodeWithText("Done").performClick()
        compose.onNodeWithText("Num 6, Space, Esc").assertIsDisplayed()

        compose.onNodeWithText("Reset all shortcuts").performScrollTo().performClick()
        compose.waitForIdle()
        assertEquals(PlayerShortcuts(), saved())
    }

    private fun press(key: Key) {
        compose.onNode(isFocused() and hasAnyAncestor(isDialog())).performKeyInput { pressKey(key) }
        compose.waitForIdle()
    }

    private fun saved() = PlayerShortcuts.decode(PlayerSettingsStorage.loadShortcuts())
}
