package com.nuvio.app.features.player

import androidx.compose.ui.input.key.Key
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class PlayerShortcutsTest {
    @Test
    fun defaultKeysAreKnownAndDoNotClash() {
        for (whileHeld in listOf(true, false)) {
            val keys = PlayerShortcutAction.entries.filter { it.whileHeld == whileHeld }.flatMap { it.defaultKeys }
            assertEquals(keys.distinct(), keys)
            assertTrue(keys.all(PlayerShortcutKeys::isKnownId))
        }
        assertEquals(PlayerShortcutAction.entries.size, PlayerShortcutAction.entries.distinctBy { it.id }.size)
    }

    @Test
    fun aKeyMovesToTheActionItWasGivenTo() {
        val shortcuts = PlayerShortcuts().withKey(PlayerShortcutAction.Mute, "n")
        assertEquals(listOf("m", "n"), shortcuts.keysFor(PlayerShortcutAction.Mute))
        assertEquals(emptyList(), shortcuts.keysFor(PlayerShortcutAction.NextEpisode))
        assertEquals(PlayerShortcutAction.Mute, shortcuts.tapActionFor("n"))

        val reset = shortcuts.withInherited(PlayerShortcutAction.NextEpisode)
        assertEquals(PlayerShortcutAction.NextEpisode, reset.tapActionFor("n"))
        assertEquals(PlayerShortcuts(), reset)
    }

    @Test
    fun tapAndHoldActionsShareAKey() {
        val shortcuts = PlayerShortcuts()
        assertEquals(PlayerShortcutAction.PlayPause, shortcuts.tapActionFor("space"))
        assertEquals(PlayerShortcutAction.HoldSpeed, shortcuts.heldActionFor("space"))
        assertNull(shortcuts.conflictFor(PlayerShortcutAction.HoldSpeed, "right"))
        assertEquals(PlayerShortcutAction.SeekForward, shortcuts.conflictFor(PlayerShortcutAction.Mute, "right"))
    }

    @Test
    fun savedShortcutsSurviveARoundTripAndIgnoreWhatIsUnknown() {
        val shortcuts = PlayerShortcuts()
            .withKey(PlayerShortcutAction.NextEpisode, "num6")
            .withoutKey(PlayerShortcutAction.Close, "escape")
        assertEquals(shortcuts, PlayerShortcuts.decode(shortcuts.encode()))
        assertNull(PlayerShortcuts().encode())
        assertEquals(PlayerShortcuts(), PlayerShortcuts.decode("not json"))
        val fromNewerVersion = PlayerShortcuts.decode("""{"dance":["d"],"mute":["x","warp"]}""")
        assertEquals(listOf("x"), fromNewerVersion.keysFor(PlayerShortcutAction.Mute))
    }

    @Test
    fun aSavedKeyWinsOverALaterDefault() {
        val shortcuts = PlayerShortcuts.decode("""{"mute":["n"]}""")
        assertEquals(PlayerShortcutAction.Mute, shortcuts.tapActionFor("n"))
        assertEquals(emptyList(), shortcuts.keysFor(PlayerShortcutAction.NextEpisode))
    }

    @Test
    fun numberPadKeysAreTheirOwnKeysAndSystemKeysAreLeftAlone() {
        assertEquals("num4", PlayerShortcutKeys.idOf(Key.NumPad4))
        assertEquals("4", PlayerShortcutKeys.idOf(Key.Four))
        for (key in listOf(Key.Back, Key.VolumeUp, Key.ShiftLeft, Key.Unknown)) assertNull(PlayerShortcutKeys.idOf(key))
    }

    @Test
    fun spaceTapsOnReleaseAndHoldsAfterADelay() = runTest {
        val events = mutableListOf<String>()
        val handler = handler(events)

        assertTrue(handler.onKeyDown("space"))
        assertTrue(events.isEmpty())
        assertTrue(handler.onKeyUp("space"))
        assertEquals(listOf("tap PlayPause"), events)

        events.clear()
        handler.onKeyDown("space")
        advanceTimeBy(PlayerShortcutKeyHandler.HOLD_DELAY_MS)
        runCurrent()
        handler.onKeyDown("space")
        assertEquals(listOf("start HoldSpeed"), events)
        handler.onKeyUp("space")
        assertEquals(listOf("start HoldSpeed", "end HoldSpeed"), events)
    }

    @Test
    fun onlyRepeatingActionsRepeat() = runTest {
        val events = mutableListOf<String>()
        val handler = handler(events)
        repeat(3) { handler.onKeyDown("right") }
        repeat(3) { handler.onKeyDown("n") }
        assertEquals(List(3) { "tap SeekForward" } + "tap NextEpisode", events)
    }

    @Test
    fun losingFocusEndsAHoldWithoutATap() = runTest {
        val events = mutableListOf<String>()
        val handler = handler(events)
        handler.onKeyDown("space")
        handler.release()
        advanceTimeBy(PlayerShortcutKeyHandler.HOLD_DELAY_MS * 2)
        assertTrue(events.isEmpty())
        assertFalse(handler.onKeyUp("space"))
    }

    @Test
    fun keysOfDisabledAndMissingActionsAreNotConsumed() = runTest {
        val events = mutableListOf<String>()
        val handler = handler(events, isEnabled = { it == PlayerShortcutAction.LockControls })
        assertFalse(handler.onKeyDown("space"))
        assertFalse(handler.onKeyDown("f9"))
        assertTrue(handler.onKeyDown("l"))
        assertEquals(listOf("tap LockControls"), events)
    }

    private fun TestScope.handler(
        events: MutableList<String>,
        isEnabled: (PlayerShortcutAction) -> Boolean = { true },
    ) = PlayerShortcutKeyHandler(
        scope = this,
        shortcuts = { PlayerShortcuts() },
        isEnabled = isEnabled,
        perform = { action, _ -> events += "tap $action" },
        startHold = { events += "start $it" },
        endHold = { events += "end $it" },
    )
}
