package com.nuvio.app.features.player

import android.content.Context
import android.hardware.input.InputManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.view.InputDevice
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.input.key.KeyEvent as ComposeKeyEvent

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

internal actual fun ComposeKeyEvent.shortcutDevice(): ConnectedShortcutDevice? = nativeKeyEvent.device?.toShortcutDevice()

internal actual fun ComposeKeyEvent.isCancelled(): Boolean = nativeKeyEvent.isCanceled

internal actual fun ComposeKeyEvent.isRepeat(): Boolean = nativeKeyEvent.repeatCount > 0

internal actual fun ComposeKeyEvent.repeatsGamepadButton(): Boolean = false

/** Android sends gamepad buttons as key events, except the triggers of some gamepads, such as those for Xbox. */
@Composable
internal actual fun GamepadButtons(
    onCancel: () -> Unit,
    onButton: (device: ConnectedShortcutDevice, key: String, pressed: Boolean) -> Unit,
) {
    val view = LocalView.current
    val currentOnButton by rememberUpdatedState(onButton)
    val triggers = remember { GamepadTriggers { device, key, pressed -> currentOnButton(device, key, pressed) } }
    // Unlike for keys, Android does not end the press of a trigger in these cases.
    val connectedDevices = rememberConnectedShortcutDevices()
    val isWindowFocused = LocalWindowInfo.current.isWindowFocused
    LaunchedEffect(connectedDevices, isWindowFocused) {
        triggers.reset()
        onCancel()
    }
    DisposableEffect(view) {
        val listener = View.OnGenericMotionListener { _, event ->
            val device = event.device
            if (event.isFromSource(InputDevice.SOURCE_JOYSTICK) && device != null &&
                !device.hasKeys(KeyEvent.KEYCODE_BUTTON_L2, KeyEvent.KEYCODE_BUTTON_R2).any { it }
            ) {
                device.toShortcutDevice()?.let { triggers.onMotion(it, event::getAxisValue) }
            }
            // The system still has to turn the stick into arrow keys.
            false
        }
        motionListeners += view to listener
        view.setOnGenericMotionListener(listener)
        onDispose {
            motionListeners -= view to listener
            view.setOnGenericMotionListener(motionListeners.lastOrNull { it.first === view }?.second)
        }
    }
}

private val motionListeners = mutableListOf<Pair<View, View.OnGenericMotionListener>>()

/** Tells when the triggers of gamepads are pressed and released from how far they are down. */
internal class GamepadTriggers(
    private val onButton: (device: ConnectedShortcutDevice, key: String, pressed: Boolean) -> Unit,
) {
    private val pressed = mutableSetOf<Pair<String, String>>()

    fun onMotion(device: ConnectedShortcutDevice, axisValue: (axis: Int) -> Float) = AXES.forEach { (key, axes) ->
        val button = device.id to key
        val wasPressed = button in pressed
        val isPressed = axes.maxOf(axisValue) >= if (wasPressed) RELEASED_BELOW else PRESSED_FROM
        if (isPressed == wasPressed) return@forEach
        if (isPressed) pressed += button else pressed -= button
        onButton(device, key, isPressed)
    }

    fun reset() = pressed.clear()

    private companion object {
        const val PRESSED_FROM = 0.5f
        const val RELEASED_BELOW = 0.3f
        val AXES = mapOf(
            "button_l2" to listOf(MotionEvent.AXIS_LTRIGGER, MotionEvent.AXIS_BRAKE),
            "button_r2" to listOf(MotionEvent.AXIS_RTRIGGER, MotionEvent.AXIS_GAS),
        )
    }
}

private fun InputDevice.toShortcutDevice(): ConnectedShortcutDevice? {
    if (isVirtual) return null
    val isGamepad = supportsSource(InputDevice.SOURCE_GAMEPAD) || supportsSource(InputDevice.SOURCE_JOYSTICK)
    val hasKeys = isGamepad || supportsSource(InputDevice.SOURCE_KEYBOARD) || supportsSource(InputDevice.SOURCE_DPAD)
    // Leaves out the buttons of the phone itself, but not a keyboard that is built in.
    val isController = isGamepad || keyboardType == InputDevice.KEYBOARD_TYPE_ALPHABETIC ||
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) isExternal else supportsSource(InputDevice.SOURCE_DPAD)
    return if (hasKeys && isController) ConnectedShortcutDevice(descriptor, name) else null
}
