package com.nuvio.app.features.player

import android.content.Context
import android.hardware.input.InputManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.view.InputDevice
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.platform.LocalContext

@Composable
internal actual fun rememberConnectedShortcutDevices(): List<ConnectedShortcutDevice> {
    val context = LocalContext.current
    val inputManager = remember(context) { context.getSystemService(Context.INPUT_SERVICE) as InputManager }
    fun connected() = inputManager.inputDeviceIds.toList()
        .mapNotNull { inputManager.getInputDevice(it)?.toShortcutDevice() }
        .distinctBy { it.id }
    var devices by remember(inputManager) { mutableStateOf(connected()) }
    DisposableEffect(inputManager) {
        val listener = object : InputManager.InputDeviceListener {
            override fun onInputDeviceAdded(deviceId: Int) { devices = connected() }
            override fun onInputDeviceRemoved(deviceId: Int) { devices = connected() }
            override fun onInputDeviceChanged(deviceId: Int) { devices = connected() }
        }
        inputManager.registerInputDeviceListener(listener, Handler(Looper.getMainLooper()))
        onDispose { inputManager.unregisterInputDeviceListener(listener) }
    }
    return devices
}

internal actual fun KeyEvent.shortcutDevice(): ConnectedShortcutDevice? = nativeKeyEvent.device?.toShortcutDevice()

internal actual fun KeyEvent.repeatsGamepadButton(): Boolean = false

/** Android sends gamepad buttons as key events. */
@Composable
internal actual fun GamepadButtons(onButton: (device: ConnectedShortcutDevice, key: String, pressed: Boolean) -> Unit) = Unit

private fun InputDevice.toShortcutDevice(): ConnectedShortcutDevice? {
    if (isVirtual) return null
    val isGamepad = supportsSource(InputDevice.SOURCE_GAMEPAD) || supportsSource(InputDevice.SOURCE_JOYSTICK)
    val hasKeys = isGamepad || supportsSource(InputDevice.SOURCE_KEYBOARD) || supportsSource(InputDevice.SOURCE_DPAD)
    // Leaves out the buttons of the phone itself, but not a keyboard that is built in.
    val isController = isGamepad || keyboardType == InputDevice.KEYBOARD_TYPE_ALPHABETIC ||
        Build.VERSION.SDK_INT < Build.VERSION_CODES.Q || isExternal
    return if (hasKeys && isController) ConnectedShortcutDevice(descriptor, name) else null
}
