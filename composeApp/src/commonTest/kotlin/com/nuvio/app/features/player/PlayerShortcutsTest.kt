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

private val SEEK_INTERVAL_MS = checkNotNull(PlayerShortcutAction.SeekForward.repeatIntervalMs)

class PlayerShortcutsTest {
    @Test
    fun defaultKeysAreKnownAndDoNotClash() {
        val keys = PlayerShortcutAction.entries.flatMap { it.defaultKeys }
        assertEquals(keys.distinct(), keys)
        assertEquals(keys, keys.map { PlayerShortcutTrigger.parse(it)?.id })
        assertEquals(PlayerShortcutAction.entries.size, PlayerShortcutAction.entries.distinctBy { it.id }.size)
    }

    @Test
    fun aKeyMovesToTheActionItWasGivenTo() {
        val shortcuts = PlayerShortcuts().withKey(PlayerShortcutAction.Mute, "n")
        assertEquals(listOf("m", "n"), shortcuts.keysFor(PlayerShortcutAction.Mute))
        assertEquals(emptyList(), shortcuts.keysFor(PlayerShortcutAction.NextEpisode))
        assertEquals(PlayerShortcutAction.Mute, shortcuts.actionFor("n"))

        val reset = shortcuts.withInherited(PlayerShortcutAction.NextEpisode)
        assertEquals(PlayerShortcutAction.NextEpisode, reset.actionFor("n"))
        assertEquals(PlayerShortcuts(), reset)
    }

    @Test
    fun aTapAndAHoldOfAKeyAreDifferent() {
        val shortcuts = PlayerShortcuts()
        assertEquals(PlayerShortcutAction.PlayPause, shortcuts.actionFor("space"))
        assertEquals(PlayerShortcutAction.HoldSpeed, shortcuts.actionFor("hold:space"))
        assertNull(shortcuts.conflictFor(PlayerShortcutAction.Mute, "hold:right"))
        assertEquals(PlayerShortcutAction.SeekForward, shortcuts.conflictFor(PlayerShortcutAction.Mute, "right"))
    }

    @Test
    fun savedShortcutsSurviveARoundTripAndIgnoreWhatIsUnknown() {
        val shortcuts = PlayerShortcuts()
            .withKey(PlayerShortcutAction.NextEpisode, "num6")
            .withKey(PlayerShortcutAction.Mute, "hold:button_l1+shift+button_a")
            .withoutKey(PlayerShortcutAction.Close, "escape")
        assertEquals(shortcuts, PlayerShortcuts.decode(shortcuts.encode()))
        assertEquals("", PlayerShortcuts().encode())
        assertEquals(PlayerShortcuts(), PlayerShortcuts.decode("not json"))
        val fromNewerVersion = PlayerShortcuts.decode("""{"dance":["d"],"mute":["x","warp","warp+x","x+shift"]}""")
        assertEquals(listOf("x"), fromNewerVersion.keysFor(PlayerShortcutAction.Mute))
    }

    @Test
    fun aSavedKeyWinsOverALaterDefault() {
        val shortcuts = PlayerShortcuts.decode("""{"mute":["n"]}""")
        assertEquals(PlayerShortcutAction.Mute, shortcuts.actionFor("n"))
        assertEquals(emptyList(), shortcuts.keysFor(PlayerShortcutAction.NextEpisode))
    }

    @Test
    fun numberPadKeysAreTheirOwnKeysAndSystemKeysAreLeftAlone() {
        assertEquals("num4", PlayerShortcutKeys.idOf(Key.NumPad4))
        assertEquals("4", PlayerShortcutKeys.idOf(Key.Four))
        for (key in listOf(Key.Back, Key.Tab, Key.VolumeUp, Key.ShiftLeft, Key.Unknown)) assertNull(PlayerShortcutKeys.idOf(key))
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
        handler.onKeyDown("space", platformRepeats = true)
        assertEquals(listOf("start HoldSpeed"), events)
        handler.onKeyUp("space")
        assertEquals(listOf("start HoldSpeed", "end HoldSpeed"), events)
    }

    @Test
    fun onlyRepeatingActionsRepeat() = runTest {
        val events = mutableListOf<String>()
        val handler = handler(events)
        for (key in listOf("right", "n")) {
            repeat(3) {
                handler.onKeyDown(key, platformRepeats = true)
                advanceTimeBy(SEEK_INTERVAL_MS + 1)
            }
        }
        assertEquals(List(3) { "tap SeekForward" } + "tap NextEpisode", events)
    }

    @Test
    fun fastRepeatsOfThePlatformAreSlowedDown() = runTest {
        val events = mutableListOf<String>()
        val handler = handler(events)
        handler.onKeyDown("right", platformRepeats = true)
        advanceTimeBy(PlayerShortcutKeyHandler.HOLD_DELAY_MS)
        // Android repeats a key every 50 ms.
        repeat(20) {
            handler.onKeyDown("right", platformRepeats = true)
            advanceTimeBy(50)
        }
        assertTrue(events.size in 4..5, "${events.size} seeks")

        // Quick presses are not repeats.
        events.clear()
        repeat(3) {
            handler.onKeyUp("right")
            handler.onKeyDown("right", platformRepeats = true)
        }
        assertEquals(List(3) { "tap SeekForward" }, events)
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
        assertFalse(handler.onKeyDown("button_b"))
        assertTrue(handler.onKeyDown("l"))
        assertEquals(listOf("tap LockControls"), events)
    }

    @Test
    fun aDisabledGamepadButtonDoesNotBecomeAnotherKey() = runTest {
        val events = mutableListOf<String>()
        val shortcuts = PlayerShortcuts().withKey(PlayerShortcutAction.PlayPause, "button_b")
        assertTrue(handler(events, shortcuts = shortcuts, isEnabled = { false }).onKeyDown("button_b"))
        assertTrue(events.isEmpty())
    }

    @Test
    fun aHoldThatCannotStartIsATap() = runTest {
        val events = mutableListOf<String>()
        val handler = handler(events, canHold = false)
        handler.onKeyDown("space")
        advanceTimeBy(PlayerShortcutKeyHandler.HOLD_DELAY_MS * 2)
        handler.onKeyUp("space")
        assertEquals(listOf("tap PlayPause"), events)
    }

    @Test
    fun anyActionCanHaveAHold() = runTest {
        val events = mutableListOf<String>()
        val shortcuts = PlayerShortcuts()
            .withKey(PlayerShortcutAction.PlayPause, "button_b")
            .withKey(PlayerShortcutAction.NextEpisode, "hold:button_b")
        val handler = handler(events, shortcuts = shortcuts)
        handler.onKeyDown("button_b")
        handler.onKeyUp("button_b")
        assertEquals(listOf("tap PlayPause"), events)
        events.clear()
        handler.onKeyDown("button_b")
        advanceTimeBy(PlayerShortcutKeyHandler.HOLD_DELAY_MS * 3)
        handler.onKeyUp("button_b")
        assertEquals(listOf("tap NextEpisode"), events)
    }

    @Test
    fun combinationsWinOverTheirSeparateKeys() = runTest {
        val events = mutableListOf<String>()
        val shortcuts = PlayerShortcuts()
            .withKey(PlayerShortcutAction.PlayPause, "button_a")
            .withKey(PlayerShortcutAction.Mute, "button_l1")
            .withKey(PlayerShortcutAction.NextEpisode, "button_l1+button_a")
        val handler = handler(events, shortcuts = shortcuts)
        handler.onKeyDown("button_l1")
        assertTrue(events.isEmpty())
        repeat(2) {
            handler.onKeyDown("button_a")
            handler.onKeyUp("button_a")
        }
        handler.onKeyUp("button_l1")
        assertEquals(List(2) { "tap NextEpisode" }, events)

        events.clear()
        handler.onKeyDown("button_l1")
        handler.onKeyUp("button_l1")
        handler.onKeyDown("button_a")
        // On another device it is not a combination.
        handler.onKeyDown("button_l1", "other")
        handler.onKeyUp("button_l1", "other")
        assertEquals(listOf("tap Mute", "tap PlayPause", "tap Mute"), events)
    }

    @Test
    fun theCombinationWithMostKeysWinsWhateverElseIsDown() = runTest {
        val events = mutableListOf<String>()
        val shortcuts = PlayerShortcuts()
            .withKey(PlayerShortcutAction.Mute, "button_r1")
            .withKey(PlayerShortcutAction.PlayPause, "button_a")
            .withKey(PlayerShortcutAction.Close, "button_l1+button_a")
            .withKey(PlayerShortcutAction.NextEpisode, "button_l1+button_r1+button_a")
        val handler = handler(events, shortcuts = shortcuts)
        listOf("right", "button_l1", "button_r1", "button_a").forEach { handler.onKeyDown(it, platformRepeats = true) }
        listOf("button_a", "button_r1").forEach { handler.onKeyUp(it) }
        assertEquals(listOf("tap SeekForward", "tap NextEpisode"), events)

        // The start of the longer combination still works on its own.
        events.clear()
        handler.onKeyDown("button_r1")
        handler.onKeyUp("button_r1")
        handler.onKeyDown("button_a")
        assertEquals(listOf("tap Mute", "tap Close"), events)
    }

    @Test
    fun aDisabledCombinationDoesNotDoTheActionOfItsFirstKey() = runTest {
        val events = mutableListOf<String>()
        val shortcuts = PlayerShortcuts()
            .withKey(PlayerShortcutAction.Mute, "button_l1")
            .withKey(PlayerShortcutAction.SeekForward, "button_l1+button_a")
        val handler = handler(events, shortcuts = shortcuts, isEnabled = { it != PlayerShortcutAction.SeekForward })
        handler.onKeyDown("button_l1")
        assertTrue(handler.onKeyDown("button_a"))
        handler.onKeyUp("button_a")
        handler.onKeyUp("button_l1")
        assertTrue(events.isEmpty())
    }

    @Test
    fun aKeyThatOnlySpeedsUpStartsAtOnce() = runTest {
        val events = mutableListOf<String>()
        val key = PlayerShortcutAction.HoldSpeed.keyFor(PlayerShortcutTrigger("button_r1"))
        assertEquals("hold:button_r1", key)
        val shortcuts = PlayerShortcuts().withKey(PlayerShortcutAction.HoldSpeed, key)
        assertEquals(PlayerShortcutAction.HoldSpeed, shortcuts.conflictFor(PlayerShortcutAction.NextEpisode, key))
        val handler = handler(events, shortcuts = shortcuts)
        handler.onKeyDown("button_r1")
        handler.onKeyUp("button_r1")
        assertEquals(listOf("start HoldSpeed", "end HoldSpeed"), events)
    }

    @Test
    fun aKeyThatStartsACombinationStillRepeatsWhenHeld() = runTest {
        val events = mutableListOf<String>()
        val handler = handler(events, shortcuts = PlayerShortcuts().withKey(PlayerShortcutAction.Mute, "right+n"))
        handler.onKeyDown("right")
        assertTrue(events.isEmpty())
        advanceTimeBy(PlayerShortcutKeyHandler.HOLD_DELAY_MS + SEEK_INTERVAL_MS + 1)
        handler.onKeyDown("n")
        advanceTimeBy(PlayerShortcutKeyHandler.HOLD_DELAY_MS)
        handler.onKeyUp("right")
        assertEquals(List(2) { "tap SeekForward" } + "tap Mute", events)
    }

    @Test
    fun aCombinationThatIsOnlyAHoldLeavesTheTapToTheKey() = runTest {
        val events = mutableListOf<String>()
        val handler = handler(events, shortcuts = PlayerShortcuts().withKey(PlayerShortcutAction.Mute, "hold:shift+n"))
        handler.onKeyDown("n", modifiers = setOf("shift"))
        handler.onKeyUp("n")
        assertEquals(listOf("tap NextEpisode"), events)
    }

    @Test
    fun aStickWorksAsOneArrowKeyAtATime() {
        assertNull(stickDirection(0.4f, 0f, current = null))
        assertEquals("right", stickDirection(0.9f, 0.3f, current = null))
        assertEquals("right", stickDirection(0.4f, 0f, current = "right"))
        assertEquals("down", stickDirection(-0.2f, -0.8f, current = null))
    }

    @Test
    fun modifiersOnlyChangeKeysThatHaveACombination() = runTest {
        val events = mutableListOf<String>()
        val shortcuts = PlayerShortcuts()
            .withKey(PlayerShortcutAction.Mute, "shift+n")
            .withKey(PlayerShortcutAction.Close, "ctrl+q")
        val handler = handler(events, shortcuts = shortcuts)
        fun press(key: String, vararg modifiers: String) =
            handler.onKeyDown(key, modifiers = modifiers.toSet()).also { handler.onKeyUp(key) }
        assertTrue(press("n", "shift"))
        assertTrue(press("s", "shift"))
        assertTrue(press("q", "ctrl"))
        assertFalse(press("n", "ctrl"))
        assertEquals(listOf("tap Mute", "tap PlaybackSpeed", "tap Close"), events)
    }

    @Test
    fun aMissedReleaseDoesNotSwallowTheNextPressOnIos() = runTest {
        val events = mutableListOf<String>()
        val handler = handler(events)
        repeat(2) { handler.onKeyDown("n", platformRepeats = false) }
        assertEquals(List(2) { "tap NextEpisode" }, events)
    }

    @Test
    fun tapsHoldsAndCombinationsAreRecorded() = runTest {
        val recorded = mutableListOf<String>()
        val recorder = PlayerShortcutRecorder(this) { recorded += it.id }
        recorder.onKeyDown("n", null)
        recorder.onKeyUp("n", null)
        recorder.onKeyDown("button_b", "pad")
        advanceTimeBy(PlayerShortcutKeyHandler.HOLD_DELAY_MS + 1)
        recorder.onKeyDown("button_b", "pad")
        recorder.onKeyUp("button_b", "pad")
        recorder.onKeyDown("button_l1", "pad")
        // Holding the first button for long is not a shortcut of its own.
        advanceTimeBy(PlayerShortcutKeyHandler.HOLD_DELAY_MS + 1)
        recorder.onKeyDown("button_a", "pad")
        recorder.onKeyUp("button_a", "pad")
        recorder.onKeyUp("button_l1", "pad")
        recorder.onKeyDown("n", null, setOf("shift"))
        recorder.onKeyUp("n", null)
        advanceTimeBy(PlayerShortcutKeyHandler.HOLD_DELAY_MS * 2)
        assertEquals(listOf("n", "hold:button_b", "button_l1+button_a", "shift+n"), recorded)
    }

    @Test
    fun heldKeysRepeatWhereThePlatformDoesNotRepeatThem() = runTest {
        val events = mutableListOf<String>()
        val handler = handler(events)
        handler.onKeyDown("right", platformRepeats = false)
        advanceTimeBy(PlayerShortcutKeyHandler.HOLD_DELAY_MS + SEEK_INTERVAL_MS + 1)
        assertEquals(List(3) { "tap SeekForward" }, events)
        handler.onKeyUp("right")
        advanceTimeBy(PlayerShortcutKeyHandler.HOLD_DELAY_MS * 2)
        assertEquals(3, events.size)
    }

    private fun TestScope.handler(
        events: MutableList<String>,
        shortcuts: PlayerShortcuts = PlayerShortcuts(),
        canHold: Boolean = true,
        isEnabled: (PlayerShortcutAction) -> Boolean = { true },
    ) = PlayerShortcutKeyHandler(
        scope = this,
        shortcuts = { shortcuts },
        isEnabled = isEnabled,
        perform = { action, _ -> events += "tap $action" },
        startHold = {
            if (canHold) events += "start $it"
            canHold
        },
        endHold = { events += "end $it" },
    )
}
