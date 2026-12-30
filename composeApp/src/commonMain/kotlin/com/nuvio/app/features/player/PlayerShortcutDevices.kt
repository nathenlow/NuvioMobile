package com.nuvio.app.features.player

import androidx.compose.runtime.Composable
import androidx.compose.ui.input.key.KeyEvent

/** A keyboard, remote or gamepad. [id] stays the same when it connects again. */
data class ConnectedShortcutDevice(val id: String, val name: String)

/** The keyboards, remotes and gamepads that are connected now. */
@Composable
internal expect fun rememberConnectedShortcutDevices(): List<ConnectedShortcutDevice>

/** The device a key was pressed on. Null when it cannot have its own profile, such as the on-screen keyboard. */
internal expect fun KeyEvent.shortcutDevice(): ConnectedShortcutDevice?

/** True for a key press that only repeats what [GamepadButtons] reports. */
internal expect fun KeyEvent.repeatsGamepadButton(): Boolean

/**
 * Reports the gamepad buttons that the platform does not send as key events. Only the last one in the
 * composition gets them.
 */
@Composable
internal expect fun GamepadButtons(onButton: (device: ConnectedShortcutDevice, key: String, pressed: Boolean) -> Unit)
