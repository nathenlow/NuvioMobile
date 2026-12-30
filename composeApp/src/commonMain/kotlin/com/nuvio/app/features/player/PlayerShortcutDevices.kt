package com.nuvio.app.features.player

import androidx.compose.runtime.Composable
import androidx.compose.ui.input.key.KeyEvent
import kotlin.math.abs

/** A keyboard, remote or gamepad. [id] stays the same when it connects again. */
data class ConnectedShortcutDevice(val id: String, val name: String)

/** The keyboards, remotes and gamepads that are connected now. */
@Composable
internal expect fun rememberConnectedShortcutDevices(): List<ConnectedShortcutDevice>

/** The device a key was pressed on. Null when it cannot have its own profile, such as the on-screen keyboard. */
internal expect fun KeyEvent.shortcutDevice(): ConnectedShortcutDevice?

private const val STICK_PRESSED_FROM = 0.5f
private const val STICK_RELEASED_BELOW = 0.3f

/** The arrow key a gamepad stick works as: only the stronger direction, so that a seek does not change the volume. */
internal fun stickDirection(x: Float, y: Float, current: String?): String? = when {
    maxOf(abs(x), abs(y)) < (if (current == null) STICK_PRESSED_FROM else STICK_RELEASED_BELOW) -> null
    abs(x) >= abs(y) -> if (x > 0) "right" else "left"
    else -> if (y > 0) "up" else "down"
}

/** True when the system ends a key press that the user did not end, such as when another window opens. */
internal expect fun KeyEvent.isCancelled(): Boolean

/** True when the key was already down. */
internal expect fun KeyEvent.isRepeat(): Boolean

/** True for a key press that only repeats what [GamepadButtons] reports. */
internal expect fun KeyEvent.repeatsGamepadButton(): Boolean

/**
 * Reports the gamepad buttons that the platform does not send as key events. Only the last one in the
 * composition gets them. [onCancel] tells that buttons which are down may never be reported as released.
 */
@Composable
internal expect fun GamepadButtons(
    onCancel: () -> Unit,
    onButton: (device: ConnectedShortcutDevice, key: String, pressed: Boolean) -> Unit,
)
