package com.nuvio.app.features.player

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.uikit.uikitEventOrNull
import platform.Foundation.NSNotificationCenter
import platform.Foundation.NSOperationQueue
import platform.GameController.GCController
import platform.GameController.GCControllerButtonInput
import platform.GameController.GCControllerDidConnectNotification
import platform.GameController.GCControllerDidDisconnectNotification
import platform.GameController.GCKeyboard
import platform.GameController.GCKeyboardDidConnectNotification
import platform.GameController.GCKeyboardDidDisconnectNotification
import platform.UIKit.UIApplicationWillResignActiveNotification
import platform.UIKit.UIPressPhase

/** iOS reports every connected keyboard as one. */
private val anyKeyboard = ConnectedShortcutDevice("keyboard", "Keyboard")

private val connectionNotifications = listOf(
    GCControllerDidConnectNotification,
    GCControllerDidDisconnectNotification,
    GCKeyboardDidConnectNotification,
    GCKeyboardDidDisconnectNotification,
)

private fun gamepads(): List<GCController> = GCController.controllers().filterIsInstance<GCController>()

/** iOS gives a gamepad no lasting id, so two of the same model count as one. */
private fun GCController.toShortcutDevice(): ConnectedShortcutDevice {
    val name = vendorName ?: productCategory
    return ConnectedShortcutDevice("gamepad:$name", name)
}

@Composable
private fun NotificationEffect(names: List<String?>, onChange: () -> Unit) {
    val currentOnChange by rememberUpdatedState(onChange)
    DisposableEffect(Unit) {
        val observers = names.map { name ->
            NSNotificationCenter.defaultCenter.addObserverForName(
                name = name,
                `object` = null,
                queue = NSOperationQueue.mainQueue,
            ) { _ -> currentOnChange() }
        }
        onDispose { observers.forEach(NSNotificationCenter.defaultCenter::removeObserver) }
    }
}

@Composable
internal actual fun rememberConnectedShortcutDevices(): List<ConnectedShortcutDevice> {
    fun connected() = (listOfNotNull(anyKeyboard.takeIf { GCKeyboard.coalescedKeyboard != null }) +
        gamepads().map { it.toShortcutDevice() }).distinctBy { it.id }
    var devices by remember { mutableStateOf(connected()) }
    NotificationEffect(connectionNotifications) { devices = connected() }
    return devices
}

internal actual fun KeyEvent.shortcutDevice(): ConnectedShortcutDevice? = anyKeyboard

internal actual fun KeyEvent.isCancelled(): Boolean = uikitEventOrNull?.phase == UIPressPhase.UIPressPhaseCancelled

internal actual fun KeyEvent.isRepeat(): Boolean = false

/** iOS also sends some gamepad buttons, such as B and X, as presses without a keyboard key. */
internal actual fun KeyEvent.repeatsGamepadButton(): Boolean {
    val press = uikitEventOrNull ?: return false
    return press.key == null && gamepads().any { it.extendedGamepad != null }
}

@Composable
internal actual fun GamepadButtons(
    onCancel: () -> Unit,
    onButton: (device: ConnectedShortcutDevice, key: String, pressed: Boolean) -> Unit,
) {
    val currentOnButton by rememberUpdatedState(onButton)
    val currentOnCancel by rememberUpdatedState(onCancel)
    NotificationEffect(connectionNotifications) { listenToGamepads() }
    NotificationEffect(listOf(GCControllerDidDisconnectNotification, UIApplicationWillResignActiveNotification)) {
        currentOnCancel()
    }
    DisposableEffect(Unit) {
        val listener: ButtonListener = { device, key, pressed -> currentOnButton(device, key, pressed) }
        buttonListeners += listener
        listenToGamepads()
        onDispose {
            buttonListeners -= listener
            if (buttonListeners.isEmpty()) {
                gamepads().forEach { gamepad ->
                    gamepad.shortcutButtons().forEach { (button, _) -> button.pressedChangedHandler = null }
                    gamepad.extendedGamepad?.leftThumbstick?.valueChangedHandler = null
                }
            }
        }
    }
}

private typealias ButtonListener = (device: ConnectedShortcutDevice, key: String, pressed: Boolean) -> Unit

private val buttonListeners = mutableListOf<ButtonListener>()

private fun listenToGamepads() = gamepads().forEach { gamepad ->
    val device = gamepad.toShortcutDevice()
    gamepad.shortcutButtons().forEach { (button, key) ->
        button.pressedChangedHandler = { _, _, pressed -> buttonListeners.lastOrNull()?.invoke(device, key, pressed) }
    }
    // Works as arrow keys, like on Android.
    var direction: String? = null
    gamepad.extendedGamepad?.leftThumbstick?.valueChangedHandler = { _, x, y ->
        val previous = direction
        direction = stickDirection(x, y, previous)
        if (direction != previous) {
            previous?.let { buttonListeners.lastOrNull()?.invoke(device, it, false) }
            direction?.let { buttonListeners.lastOrNull()?.invoke(device, it, true) }
        }
    }
}

/** The same key ids that Android uses for these buttons. */
private fun GCController.shortcutButtons(): List<Pair<GCControllerButtonInput, String>> {
    val pad = extendedGamepad ?: return emptyList()
    return listOfNotNull(
        pad.buttonA to "button_a",
        pad.buttonB to "button_b",
        pad.buttonX to "button_x",
        pad.buttonY to "button_y",
        pad.leftShoulder to "button_l1",
        pad.rightShoulder to "button_r1",
        pad.leftTrigger to "button_l2",
        pad.rightTrigger to "button_r2",
        pad.buttonMenu to "button_start",
        pad.buttonOptions?.let { it to "button_select" },
        pad.dpad.up to "up",
        pad.dpad.down to "down",
        pad.dpad.left to "left",
        pad.dpad.right to "right",
    )
}
