package com.nuvio.app.features.player

import com.nuvio.app.isIos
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
    SwitchProfile("switch_profile", Res.string.player_shortcut_switch_profile, listOf("p")),
    Close("close", Res.string.player_shortcut_close, listOf("escape")),
}

/** The keys of every action: those in [changed], and for the others the ones of [base] or the defaults. */
data class PlayerShortcuts(
    val changed: Map<PlayerShortcutAction, List<String>> = emptyMap(),
    private val base: PlayerShortcuts? = null,
) {
    /** Without the changes, before other actions took any of the keys. */
    fun inheritedKeysFor(action: PlayerShortcutAction): List<String> = base?.keysFor(action) ?: action.defaultKeys

    /** A key given to another action no longer counts as an inherited one. */
    fun keysFor(action: PlayerShortcutAction): List<String> = changed[action]
        ?: inheritedKeysFor(action).filterNot { key ->
            changed.any { (other, keys) -> other.competesWith(action) && key in keys }
        }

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

    /** Also takes the inherited keys back from the actions that use them now. */
    fun withInherited(action: PlayerShortcutAction): PlayerShortcuts =
        withKeys(action, inheritedKeysFor(action)).let { it.copy(changed = it.changed - action) }

    /** Keys of a profile stay its own when the universal ones are the same, as those can change later. */
    private fun withKeys(action: PlayerShortcutAction, keys: List<String>): PlayerShortcuts = copy(
        changed = (changed.mapValues { (other, otherKeys) ->
            if (other.competesWith(action)) otherKeys - keys.toSet() else otherKeys
        } + (action to keys)).filter { (other, otherKeys) -> base != null || otherKeys != inheritedKeysFor(other) },
    )

    fun encode(): String = if (changed.isEmpty()) "" else Json.encodeToString(encodeShortcutKeys(changed))

    companion object {
        fun decode(value: String?): PlayerShortcuts {
            if (value.isNullOrBlank()) return PlayerShortcuts()
            val saved = runCatching { Json.decodeFromString<Map<String, List<String>>>(value) }.getOrNull()
            return PlayerShortcuts(decodeShortcutKeys(saved.orEmpty()))
        }
    }
}

internal fun encodeShortcutKeys(keys: Map<PlayerShortcutAction, List<String>>): Map<String, List<String>> =
    keys.entries.associate { (action, actionKeys) -> action.id to actionKeys }

internal fun decodeShortcutKeys(saved: Map<String, List<String>>): Map<PlayerShortcutAction, List<String>> =
    PlayerShortcutAction.entries.mapNotNull { action ->
        saved[action.id]?.let { keys -> action to keys.filter(PlayerShortcutKeys::isKnownId).distinct() }
    }.toMap()

private fun PlayerShortcutAction.competesWith(other: PlayerShortcutAction): Boolean =
    this != other && whileHeld == other.whileHeld

/** Turns key presses into actions, and tells a tap from a hold when a key does both. Each device has its own shortcuts. */
internal class PlayerShortcutKeyHandler(
    private val scope: CoroutineScope,
    private val shortcuts: (deviceId: String?) -> PlayerShortcuts,
    private val isEnabled: (PlayerShortcutAction) -> Boolean,
    private val perform: (action: PlayerShortcutAction, deviceId: String?) -> Unit,
    /** False when it could not start; the key then only does its tap action. */
    private val startHold: (PlayerShortcutAction) -> Boolean,
    private val endHold: (PlayerShortcutAction) -> Unit,
    /** Android sends a key again and again while it is held, iOS only once. */
    private val repeatsKeys: Boolean = isIos,
) {
    private class Press(val tap: PlayerShortcutAction?, val held: PlayerShortcutAction?) {
        var job: Job? = null
        var isHolding = false
    }

    private val presses = mutableMapOf<Pair<String?, String>, Press>()

    /** False when the key does nothing here, so the system can use it. */
    fun onKeyDown(key: String, deviceId: String? = null): Boolean {
        presses[deviceId to key]?.let { press ->
            if (press.held == null && press.tap?.repeats == true && isEnabled(press.tap)) perform(press.tap, deviceId)
            return true
        }
        val deviceShortcuts = shortcuts(deviceId)
        val tapAction = deviceShortcuts.tapActionFor(key)
        val heldAction = deviceShortcuts.heldActionFor(key)
        val tap = tapAction?.takeIf(isEnabled)
        val held = heldAction?.takeIf(isEnabled)
        if (tap == null && held == null) {
            // Android turns an unused gamepad button into another key, such as B into Back.
            return (tapAction != null || heldAction != null) && PlayerShortcutKeys.isGamepadButton(key)
        }
        val press = Press(tap, held)
        presses[deviceId to key] = press
        when {
            held == null -> tap?.let {
                perform(it, deviceId)
                if (repeatsKeys && it.repeats) press.job = scope.launch {
                    delay(HOLD_DELAY_MS)
                    while (true) {
                        if (isEnabled(it)) perform(it, deviceId)
                        delay(REPEAT_INTERVAL_MS)
                    }
                }
            }
            tap == null -> hold(press, held)
            else -> press.job = scope.launch {
                delay(HOLD_DELAY_MS)
                hold(press, held)
            }
        }
        return true
    }

    fun onKeyUp(key: String, deviceId: String? = null): Boolean {
        val press = presses.remove(deviceId to key) ?: return false
        val wasHolding = press.isHolding
        stop(press)
        if (!wasHolding && press.held != null && press.tap != null && isEnabled(press.tap)) perform(press.tap, deviceId)
        return true
    }

    /** Ends every press, for when the player will not hear the key being released. */
    fun release() {
        val open = presses.values.toList()
        presses.clear()
        open.forEach(::stop)
    }

    private fun hold(press: Press, action: PlayerShortcutAction) {
        press.isHolding = startHold(action)
    }

    private fun stop(press: Press) {
        press.job?.cancel()
        if (press.isHolding) press.held?.let(endHold)
    }

    companion object {
        const val HOLD_DELAY_MS = 400L
        const val REPEAT_INTERVAL_MS = 150L
    }
}
