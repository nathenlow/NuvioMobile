package com.nuvio.app.features.player

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.serialization.json.Json
import nuvio.composeapp.generated.resources.*
import org.jetbrains.compose.resources.StringResource

/** What a key can do in the player. [id] is saved and synced, so it must not change. */
enum class PlayerShortcutAction(
    val id: String,
    val labelRes: StringResource,
    val defaultKeys: List<String>,
    /** Repeats while the key is held down. */
    val repeats: Boolean = false,
    /** Lasts for as long as the key is held down. Such an action may share its key with a tap action. */
    val whileHeld: Boolean = false,
) {
    PlayPause("play_pause", Res.string.player_shortcut_play_pause, listOf("space")),
    HoldSpeed("hold_speed", Res.string.player_shortcut_hold_speed, listOf("space"), whileHeld = true),
    SeekBack("seek_back", Res.string.compose_player_seek_back_10, listOf("left"), repeats = true),
    SeekForward("seek_forward", Res.string.compose_player_seek_forward_10, listOf("right"), repeats = true),
    NextEpisode("next_episode", Res.string.player_shortcut_next_episode, listOf("n")),
    SkipSegment("skip_segment", Res.string.player_shortcut_skip_segment, listOf("i")),
    PlaybackSpeed("playback_speed", Res.string.player_shortcut_playback_speed, listOf("s")),
    VolumeUp("volume_up", Res.string.player_shortcut_volume_up, listOf("up"), repeats = true),
    VolumeDown("volume_down", Res.string.player_shortcut_volume_down, listOf("down"), repeats = true),
    Mute("mute", Res.string.player_shortcut_mute, listOf("m")),
    ToggleSubtitles("toggle_subtitles", Res.string.player_shortcut_toggle_subtitles, listOf("c")),
    SubtitleMenu("subtitle_menu", Res.string.player_shortcut_subtitle_menu, listOf("v")),
    AudioMenu("audio_menu", Res.string.player_shortcut_audio_menu, listOf("a")),
    Sources("sources", Res.string.player_shortcut_sources, listOf("o")),
    Episodes("episodes", Res.string.player_shortcut_episodes, listOf("e")),
    ResizeMode("resize_mode", Res.string.player_shortcut_resize_mode, listOf("r")),
    LockControls("lock_controls", Res.string.player_shortcut_lock_controls, listOf("l")),
    Close("close", Res.string.player_shortcut_close, listOf("escape")),
}

/** The keys of every action: the defaults, apart from the actions the user changed. */
data class PlayerShortcuts(
    private val changed: Map<PlayerShortcutAction, List<String>> = emptyMap(),
) {
    val isDefault: Boolean get() = changed.isEmpty()

    /** A key given to another action no longer counts as a default. */
    fun keysFor(action: PlayerShortcutAction): List<String> = changed[action]
        ?: action.defaultKeys.filterNot { key -> changed.any { (other, keys) -> other.competesWith(action) && key in keys } }

    fun tapActionFor(key: String): PlayerShortcutAction? =
        PlayerShortcutAction.entries.firstOrNull { !it.whileHeld && key in keysFor(it) }

    fun heldActionFor(key: String): PlayerShortcutAction? =
        PlayerShortcutAction.entries.firstOrNull { it.whileHeld && key in keysFor(it) }

    /** The action that would lose [key] if it were given to [action]. */
    fun conflictFor(action: PlayerShortcutAction, key: String): PlayerShortcutAction? =
        PlayerShortcutAction.entries.firstOrNull { it.competesWith(action) && key in keysFor(it) }

    fun withKey(action: PlayerShortcutAction, key: String): PlayerShortcuts =
        withKeys(action, (keysFor(action) + key).distinct())

    fun withoutKey(action: PlayerShortcutAction, key: String): PlayerShortcuts =
        withKeys(action, keysFor(action) - key)

    /** Also takes the default keys back from the actions that use them now. */
    fun withDefaults(action: PlayerShortcutAction): PlayerShortcuts = withKeys(action, action.defaultKeys)

    private fun withKeys(action: PlayerShortcutAction, keys: List<String>): PlayerShortcuts = PlayerShortcuts(
        PlayerShortcutAction.entries
            .associateWith { other ->
                when {
                    other == action -> keys
                    other.competesWith(action) -> keysFor(other) - keys.toSet()
                    else -> keysFor(other)
                }
            }
            .filter { (other, otherKeys) -> otherKeys != other.defaultKeys },
    )

    /** Null when nothing was changed. */
    fun encode(): String? =
        if (changed.isEmpty()) null else Json.encodeToString(changed.entries.associate { (action, keys) -> action.id to keys })

    companion object {
        fun decode(value: String?): PlayerShortcuts {
            if (value.isNullOrBlank()) return PlayerShortcuts()
            val saved = runCatching { Json.decodeFromString<Map<String, List<String>>>(value) }.getOrNull()
                ?: return PlayerShortcuts()
            return PlayerShortcuts(
                PlayerShortcutAction.entries.mapNotNull { action ->
                    saved[action.id]?.let { keys -> action to keys.filter(PlayerShortcutKeys::isKnownId).distinct() }
                }.toMap(),
            )
        }
    }
}

private fun PlayerShortcutAction.competesWith(other: PlayerShortcutAction): Boolean =
    this != other && whileHeld == other.whileHeld

/** Turns key presses into actions, and tells a tap from a hold when a key does both. */
internal class PlayerShortcutKeyHandler(
    private val scope: CoroutineScope,
    private val shortcuts: () -> PlayerShortcuts,
    private val isEnabled: (PlayerShortcutAction) -> Boolean,
    private val perform: (PlayerShortcutAction) -> Unit,
    private val startHold: (PlayerShortcutAction) -> Unit,
    private val endHold: (PlayerShortcutAction) -> Unit,
) {
    private class Press(val tap: PlayerShortcutAction?, val held: PlayerShortcutAction?) {
        var holdJob: Job? = null
        var isHolding = false
    }

    private val presses = mutableMapOf<String, Press>()

    /** False when the key does nothing here, so the system can use it. */
    fun onKeyDown(key: String): Boolean {
        presses[key]?.let { press ->
            if (press.held == null && press.tap?.repeats == true && isEnabled(press.tap)) perform(press.tap)
            return true
        }
        val tap = shortcuts().tapActionFor(key)?.takeIf(isEnabled)
        val held = shortcuts().heldActionFor(key)?.takeIf(isEnabled)
        if (tap == null && held == null) return false
        val press = Press(tap, held)
        presses[key] = press
        when {
            held == null -> tap?.let(perform)
            tap == null -> hold(press, held)
            else -> press.holdJob = scope.launch {
                delay(HOLD_DELAY_MS)
                hold(press, held)
            }
        }
        return true
    }

    fun onKeyUp(key: String): Boolean {
        val press = presses.remove(key) ?: return false
        val wasHolding = press.isHolding
        stop(press)
        if (!wasHolding && press.held != null && press.tap != null && isEnabled(press.tap)) perform(press.tap)
        return true
    }

    /** Ends every press, for when the player will not hear the key being released. */
    fun release() {
        val open = presses.values.toList()
        presses.clear()
        open.forEach(::stop)
    }

    private fun hold(press: Press, action: PlayerShortcutAction) {
        press.isHolding = true
        startHold(action)
    }

    private fun stop(press: Press) {
        press.holdJob?.cancel()
        if (press.isHolding) press.held?.let(endHold)
    }

    companion object {
        const val HOLD_DELAY_MS = 400L
    }
}
