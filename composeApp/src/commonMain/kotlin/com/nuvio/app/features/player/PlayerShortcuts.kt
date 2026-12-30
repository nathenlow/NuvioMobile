package com.nuvio.app.features.player

import kotlinx.serialization.json.Json
import nuvio.composeapp.generated.resources.*
import org.jetbrains.compose.resources.StringResource

/** What a key can do in the player. [id] is saved and synced, so it must not change. */
enum class PlayerShortcutAction(
    val id: String,
    val labelRes: StringResource,
    val defaultKeys: List<String>,
    /** How often it is done again while the key is held down. Null when it is not. */
    val repeatIntervalMs: Long? = null,
    /** Lasts for as long as the key is held down, so its keys are always holds. */
    val whileHeld: Boolean = false,
) {
    PlayPause("play_pause", Res.string.player_shortcut_play_pause, listOf("space")),
    HoldSpeed("hold_speed", Res.string.player_shortcut_hold_speed, listOf("hold:space"), whileHeld = true),
    SeekBack("seek_back", Res.string.compose_player_seek_back_10, listOf("left"), repeatIntervalMs = 300L),
    SeekForward("seek_forward", Res.string.compose_player_seek_forward_10, listOf("right"), repeatIntervalMs = 300L),
    NextEpisode("next_episode", Res.string.player_shortcut_next_episode, listOf("n")),
    SkipSegment("skip_segment", Res.string.player_shortcut_skip_segment, listOf("i")),
    PlaybackSpeed("playback_speed", Res.string.player_shortcut_playback_speed, listOf("s")),
    VolumeUp("volume_up", Res.string.player_shortcut_volume_up, listOf("up"), repeatIntervalMs = 150L),
    VolumeDown("volume_down", Res.string.player_shortcut_volume_down, listOf("down"), repeatIntervalMs = 150L),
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
    ;

    internal fun keyFor(trigger: PlayerShortcutTrigger): String =
        (if (whileHeld) trigger.copy(isHold = true) else trigger).id
}

/**
 * The keys of every action: those in [changed], and for the others the ones of [base] or the defaults. A key
 * here is the id of a [PlayerShortcutTrigger], so a tap and a hold of one key are two different ones.
 */
data class PlayerShortcuts(
    val changed: Map<PlayerShortcutAction, List<String>> = emptyMap(),
    private val base: PlayerShortcuts? = null,
) {
    /** Without the changes, before other actions took any of the keys. */
    fun inheritedKeysFor(action: PlayerShortcutAction): List<String> = base?.keysFor(action) ?: action.defaultKeys

    /** A key given to another action no longer counts as an inherited one. */
    fun keysFor(action: PlayerShortcutAction): List<String> = changed[action]
        ?: inheritedKeysFor(action).filterNot { key ->
            changed.any { (other, keys) -> other != action && key in keys }
        }

    fun actionFor(key: String): PlayerShortcutAction? =
        PlayerShortcutAction.entries.firstOrNull { key in keysFor(it) }

    /** The action that would lose [key] if it were given to [action]. */
    fun conflictFor(action: PlayerShortcutAction, key: String): PlayerShortcutAction? =
        PlayerShortcutAction.entries.firstOrNull { it != action && key in keysFor(it) }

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
            if (other != action) otherKeys - keys.toSet() else otherKeys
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
        saved[action.id]?.let { keys -> action to keys.mapNotNull { PlayerShortcutTrigger.parse(it)?.let(action::keyFor) }.distinct() }
    }.toMap()
