package com.nuvio.app.features.player

import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.isAltPressed
import androidx.compose.ui.input.key.isCtrlPressed
import androidx.compose.ui.input.key.isMetaPressed
import androidx.compose.ui.input.key.isShiftPressed
import com.nuvio.app.isIos

/**
 * Names for the keys of keyboards, number pads and remotes. Key codes differ between Android and iOS,
 * so saved and synced shortcuts use these ids instead.
 */
internal object PlayerShortcutKeys {
    private class NamedKey(val id: String, val key: Key, val label: String)

    private val letters = listOf(
        Key.A, Key.B, Key.C, Key.D, Key.E, Key.F, Key.G, Key.H, Key.I, Key.J, Key.K, Key.L, Key.M,
        Key.N, Key.O, Key.P, Key.Q, Key.R, Key.S, Key.T, Key.U, Key.V, Key.W, Key.X, Key.Y, Key.Z,
    )
    private val digits = listOf(
        Key.Zero, Key.One, Key.Two, Key.Three, Key.Four, Key.Five, Key.Six, Key.Seven, Key.Eight, Key.Nine,
    )
    private val numberPadDigits = listOf(
        Key.NumPad0, Key.NumPad1, Key.NumPad2, Key.NumPad3, Key.NumPad4,
        Key.NumPad5, Key.NumPad6, Key.NumPad7, Key.NumPad8, Key.NumPad9,
    )
    private val functionKeys = listOf(
        Key.F1, Key.F2, Key.F3, Key.F4, Key.F5, Key.F6, Key.F7, Key.F8, Key.F9, Key.F10, Key.F11, Key.F12,
    )

    private val named: List<NamedKey> = buildList {
        letters.forEachIndexed { index, key -> ('a' + index).let { add(NamedKey("$it", key, "${it.uppercaseChar()}")) } }
        digits.forEachIndexed { index, key -> add(NamedKey("$index", key, "$index")) }
        numberPadDigits.forEachIndexed { index, key -> add(NamedKey("num$index", key, "Num $index")) }
        functionKeys.forEachIndexed { index, key -> add(NamedKey("f${index + 1}", key, "F${index + 1}")) }
        add(NamedKey("space", Key.Spacebar, "Space"))
        add(NamedKey("left", Key.DirectionLeft, "←"))
        add(NamedKey("right", Key.DirectionRight, "→"))
        add(NamedKey("up", Key.DirectionUp, "↑"))
        add(NamedKey("down", Key.DirectionDown, "↓"))
        add(NamedKey("center", Key.DirectionCenter, "OK"))
        add(NamedKey("enter", Key.Enter, "Enter"))
        add(NamedKey("escape", Key.Escape, "Esc"))
        add(NamedKey("backspace", Key.Backspace, "Backspace"))
        add(NamedKey("delete", Key.Delete, "Delete"))
        add(NamedKey("insert", Key.Insert, "Insert"))
        add(NamedKey("home", Key.MoveHome, "Home"))
        add(NamedKey("end", Key.MoveEnd, "End"))
        add(NamedKey("page_up", Key.PageUp, "Page Up"))
        add(NamedKey("page_down", Key.PageDown, "Page Down"))
        add(NamedKey("comma", Key.Comma, ","))
        add(NamedKey("period", Key.Period, "."))
        add(NamedKey("slash", Key.Slash, "/"))
        add(NamedKey("backslash", Key.Backslash, "\\"))
        add(NamedKey("semicolon", Key.Semicolon, ";"))
        add(NamedKey("apostrophe", Key.Apostrophe, "'"))
        add(NamedKey("left_bracket", Key.LeftBracket, "["))
        add(NamedKey("right_bracket", Key.RightBracket, "]"))
        add(NamedKey("minus", Key.Minus, "-"))
        add(NamedKey("equals", Key.Equals, "="))
        add(NamedKey("grave", Key.Grave, "`"))
        add(NamedKey("num_add", Key.NumPadAdd, "Num +"))
        add(NamedKey("num_subtract", Key.NumPadSubtract, "Num -"))
        add(NamedKey("num_multiply", Key.NumPadMultiply, "Num *"))
        add(NamedKey("num_divide", Key.NumPadDivide, "Num /"))
        add(NamedKey("num_dot", Key.NumPadDot, "Num ."))
        add(NamedKey("num_equals", Key.NumPadEquals, "Num ="))
        add(NamedKey("num_enter", Key.NumPadEnter, "Num Enter"))
        add(NamedKey("media_play_pause", Key.MediaPlayPause, "⏯"))
        add(NamedKey("media_play", Key.MediaPlay, "Media Play"))
        add(NamedKey("media_pause", Key.MediaPause, "Media Pause"))
        add(NamedKey("media_stop", Key.MediaStop, "Media Stop"))
        add(NamedKey("media_next", Key.MediaNext, "Media Next"))
        add(NamedKey("media_previous", Key.MediaPrevious, "Media Previous"))
        add(NamedKey("media_forward", Key.MediaFastForward, "Media Forward"))
        add(NamedKey("media_rewind", Key.MediaRewind, "Media Rewind"))
        add(NamedKey("button_a", Key.ButtonA, "Button A"))
        add(NamedKey("button_b", Key.ButtonB, "Button B"))
        add(NamedKey("button_x", Key.ButtonX, "Button X"))
        add(NamedKey("button_y", Key.ButtonY, "Button Y"))
        add(NamedKey("button_l1", Key.ButtonL1, "Button L1"))
        add(NamedKey("button_r1", Key.ButtonR1, "Button R1"))
        add(NamedKey("button_l2", Key.ButtonL2, "Button L2"))
        add(NamedKey("button_r2", Key.ButtonR2, "Button R2"))
        add(NamedKey("button_start", Key.ButtonStart, "Button Start"))
        add(NamedKey("button_select", Key.ButtonSelect, "Button Select"))
    }

    private val byKey = named.associateBy { it.key }
    private val byId = named.associateBy { it.id }

    /** Compose has no working keys for these on iOS, only their USB codes. */
    private val iosIds = if (isIos) mapOf(73L to "insert", 99L to "num_dot", 103L to "num_equals") else emptyMap()

    /** Keys that the system, key combinations or moving between buttons need. */
    private val reserved = setOf(
        Key.Tab,
        Key.Unknown, Key.Back, Key.SystemHome, Key.AppSwitch, Key.Power, Key.Sleep, Key.WakeUp,
        Key.VolumeUp, Key.VolumeDown, Key.VolumeMute,
        Key.ShiftLeft, Key.ShiftRight, Key.CtrlLeft, Key.CtrlRight, Key.AltLeft, Key.AltRight,
        Key.MetaLeft, Key.MetaRight, Key.Function, Key.CapsLock, Key.NumLock, Key.ScrollLock,
    )

    /** Null for keys that cannot be a shortcut. Keys without a name only work on the platform they were set on. */
    fun idOf(key: Key): String? = byKey[key]?.id
        ?: iosIds[key.keyCode]
        ?: if (key in reserved) null else "$rawPrefix${key.keyCode}"

    fun labelOf(id: String): String = byId[id]?.label
        ?: modifiers[id]
        // Android keeps its own key code in the upper half of the Compose one.
        ?: "Key ${id.substringAfter(':').toLongOrNull()?.let { if (id.startsWith("android:")) it shr 32 else it } ?: id}"

    fun isKnownId(id: String): Boolean =
        id in byId || (RAW_PREFIXES.any(id::startsWith) && id.substringAfter(':').toLongOrNull() != null)

    const val SHIFT = "shift"

    /** Only work together with another key. */
    private val modifiers = mapOf(
        SHIFT to "Shift",
        "ctrl" to "Ctrl",
        "alt" to if (isIos) "Option" else "Alt",
        "meta" to if (isIos) "Cmd" else "Meta",
    )

    fun isModifier(id: String): Boolean = id in modifiers

    fun modifiersOf(event: KeyEvent): Set<String> = buildSet {
        if (event.isShiftPressed) add(SHIFT)
        if (event.isCtrlPressed) add("ctrl")
        if (event.isAltPressed) add("alt")
        if (event.isMetaPressed) add("meta")
    }

    fun isGamepadButton(id: String): Boolean = id.startsWith("button_")

    private val rawPrefix = if (isIos) "ios:" else "android:"
    private val RAW_PREFIXES = listOf("ios:", "android:")
}
