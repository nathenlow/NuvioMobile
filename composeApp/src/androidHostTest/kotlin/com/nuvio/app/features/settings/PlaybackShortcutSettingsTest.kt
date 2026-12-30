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
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.isFocused
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.withKeyDown
import com.nuvio.app.core.ui.NuvioTheme
import com.nuvio.app.features.player.ConnectedShortcutDevice
import com.nuvio.app.features.player.PlayerSettingsRepository
import com.nuvio.app.features.player.PlayerSettingsStorage
import com.nuvio.app.features.player.PlayerShortcutAction
import com.nuvio.app.features.player.PlayerShortcutProfile
import com.nuvio.app.features.player.PlayerShortcutSetup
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
        showPage()
        compose.onNodeWithText("Next episode").performScrollTo().performClick()
        press(Key.NumPad6)
        press(Key.Spacebar)
        press(Key.Escape)
        compose.onNodeWithText("Esc no longer controls “Close player”.").assertIsDisplayed()
        assertEquals(listOf("n", "num6", "space", "escape"), saved().universal.keysFor(PlayerShortcutAction.NextEpisode))
        assertEquals(emptyList(), saved().universal.keysFor(PlayerShortcutAction.PlayPause))

        // Pressing a button in the dialog must not stop it from listening.
        compose.onNodeWithContentDescription("Remove Num 6").performClick()
        press(Key.NumPad6)
        compose.onNodeWithContentDescription("Remove N").performClick()
        assertEquals(listOf("space", "escape", "num6"), saved().universal.keysFor(PlayerShortcutAction.NextEpisode))
        compose.onNodeWithText("Done").performClick()
        compose.onNodeWithText("Space, Esc, Num 6").assertIsDisplayed()

        compose.onNodeWithText("Reset all shortcuts").performScrollTo().performClick()
        compose.onNodeWithText("Reset").performClick()
        compose.waitForIdle()
        assertEquals(PlayerShortcuts(), saved().universal)
    }

    @Test
    fun holdsAndCombinationsCanBeAdded() {
        showPage()
        compose.onNodeWithText("Next episode").performScrollTo().performClick()
        compose.onNode(isFocused() and hasAnyAncestor(isDialog())).performKeyInput {
            pressKey(Key.ButtonB, 1_000L)
            withKeyDown(Key.ButtonL1) { pressKey(Key.ButtonA) }
            withKeyDown(Key.ShiftLeft) { pressKey(Key.X) }
        }
        compose.waitForIdle()
        compose.onNodeWithText("Done").performClick()
        compose.onNodeWithText("N, Hold Button B, Button L1 + Button A, Shift + X").assertIsDisplayed()
    }

    @Test
    fun aNewKeyIsScrolledIntoView() {
        showPage()
        compose.onNodeWithText("Next episode").performScrollTo().performClick()
        for (key in listOf(Key.One, Key.Two, Key.Three, Key.Four, Key.Five, Key.Six, Key.Seven)) press(key)
        compose.onNodeWithContentDescription("Remove 7").assertIsDisplayed()
    }

    @Test
    fun theKeyDialogCanBeLeftWithTheKeyboard() {
        showPage()
        compose.onNodeWithText("Next episode").performScrollTo().performClick()
        // Past the button that removes N.
        repeat(2) { press(Key.Tab) }
        press(Key.Enter)
        compose.onNode(isDialog()).assertDoesNotExist()
        assertEquals(PlayerShortcuts(), saved().universal)
    }

    @Test
    fun aGamepadGetsItsOwnProfile() {
        devices = listOf(ConnectedShortcutDevice("pad", "Pad"))
        showPage()
        compose.onNodeWithText("Connected · Universal").assertIsDisplayed()
        // Added directly: a text field in a dialog never becomes idle in Robolectric.
        PlayerSettingsRepository.updateShortcuts { it.withProfile(PlayerShortcutProfile("films", "Films")) }
        compose.onNodeWithText("Films").performClick()

        compose.onNodeWithText("Next episode").performScrollTo().performClick()
        press(Key.ButtonA)
        compose.onNodeWithText("Done").performClick()
        compose.onNodeWithText("N, Button A").assertIsDisplayed()

        compose.onNodeWithText("Pad").performScrollTo().performClick()
        compose.onNode(hasText("Films") and hasAnyAncestor(isDialog())).performClick()
        compose.onNodeWithText("Done").performClick()
        compose.onNodeWithText("Connected · Films").assertIsDisplayed()
        compose.onNodeWithText("Linked to: Pad").assertIsDisplayed()
        assertEquals(PlayerShortcutAction.NextEpisode, saved().shortcutsFor("pad").actionFor("button_a"))
        assertEquals(null, saved().shortcutsFor("other").actionFor("button_a"))
    }

    private var devices = emptyList<ConnectedShortcutDevice>()

    private fun showPage() {
        compose.setContent {
            val settings by PlayerSettingsRepository.uiState.collectAsState()
            NuvioTheme {
                LazyColumn(Modifier.fillMaxSize()) {
                    item { PlaybackShortcutSettings(isTablet = false, setup = settings.shortcuts, connectedDevices = devices) }
                }
            }
        }
    }

    private fun press(key: Key) {
        compose.onNode(isFocused() and hasAnyAncestor(isDialog())).performKeyInput { pressKey(key) }
        compose.waitForIdle()
    }

    private fun saved() = PlayerShortcutSetup.decode(
        PlayerSettingsStorage.loadShortcuts(),
        PlayerSettingsStorage.loadShortcutProfiles(),
        PlayerSettingsStorage.loadShortcutDevices(),
    )
}
