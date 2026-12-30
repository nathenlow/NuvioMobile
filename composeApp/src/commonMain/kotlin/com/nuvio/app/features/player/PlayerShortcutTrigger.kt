package com.nuvio.app.features.player

import com.nuvio.app.isIos
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * How a shortcut is pressed: [key] on its own or while [heldKeys] are down, tapped or held. [id] is saved and
 * synced, such as "n", "hold:button_b" or "button_l1+button_a".
 */
internal data class PlayerShortcutTrigger(
    val key: String,
    val heldKeys: Set<String> = emptySet(),
    val isHold: Boolean = false,
) {
    val id: String = (if (isHold) HOLD_PREFIX else "") + (heldKeys.sorted() + key).joinToString(SEPARATOR)

    val keyLabel: String get() = (heldKeys.sorted() + key).joinToString(" + ", transform = PlayerShortcutKeys::labelOf)

    /** True when [other] needs the keys of this one to be down already. */
    fun startsOff(other: PlayerShortcutTrigger): Boolean = other.heldKeys.containsAll(heldKeys + key)

    companion object {
        private const val HOLD_PREFIX = "hold:"
        private const val SEPARATOR = "+"

        /** Null when a key is unknown. */
        fun parse(id: String): PlayerShortcutTrigger? {
            val keys = id.removePrefix(HOLD_PREFIX).split(SEPARATOR)
            val heldKeys = keys.dropLast(1)
            if (!PlayerShortcutKeys.isKnownId(keys.last())) return null
            if (!heldKeys.all { PlayerShortcutKeys.isKnownId(it) || PlayerShortcutKeys.isModifier(it) }) return null
            return PlayerShortcutTrigger(keys.last(), heldKeys.toSet(), isHold = id.startsWith(HOLD_PREFIX))
        }
    }
}

/** Turns key presses into actions. Each device has its own shortcuts. */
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
    private class Press {
        var job: Job? = null
        /** Done again each time the platform repeats the key. */
        var repeating: PlayerShortcutAction? = null
        /** Done when the key is released, unless it was held or used for a combination. */
        var onRelease: PlayerShortcutAction? = null
        var holding: PlayerShortcutAction? = null
    }

    private val presses = mutableMapOf<Pair<String?, String>, Press>()

    /** False when the key does nothing here, so the system can use it. */
    fun onKeyDown(key: String, deviceId: String? = null, modifiers: Set<String> = emptySet()): Boolean {
        presses[deviceId to key]?.let { press ->
            if (!repeatsKeys) {
                press.repeating?.takeIf(isEnabled)?.let { perform(it, deviceId) }
                return true
            }
            // iOS does not repeat keys, so it did not report the release.
            presses -= deviceId to key
            stop(press)
        }
        val deviceShortcuts = shortcuts(deviceId)
        val triggers = PlayerShortcutAction.entries.flatMap(deviceShortcuts::keysFor).mapNotNull(PlayerShortcutTrigger::parse)
        val trigger = findTrigger(key, deviceId, modifiers, triggers) ?: return false
        val startsCombination = triggers.any(trigger::startsOff)
        val tapAction = deviceShortcuts.actionFor(trigger.id)
        val heldAction = deviceShortcuts.actionFor(trigger.copy(isHold = true).id)
        val tap = tapAction?.takeIf(isEnabled)
        val held = heldAction?.takeIf(isEnabled)
        if (tap == null && held == null && !startsCombination) {
            // Android turns an unused gamepad button into another key, such as B into Back.
            return PlayerShortcutKeys.isGamepadButton(key)
        }

        trigger.heldKeys.forEach { heldKey ->
            presses[deviceId to heldKey]?.let {
                it.job?.cancel()
                it.onRelease = null
            }
        }
        val press = Press()
        presses[deviceId to key] = press
        when {
            held != null -> press.holdAfterDelay(held, deviceId)
            tap?.whileHeld == true -> if (startsCombination) press.holdAfterDelay(tap, deviceId) else press.hold(tap)
            tap != null && !startsCombination -> {
                perform(tap, deviceId)
                if (tap.repeats) {
                    press.repeating = tap
                    if (repeatsKeys) press.job = scope.launch {
                        delay(HOLD_DELAY_MS)
                        repeatAction(tap, deviceId)
                    }
                }
            }
        }
        if (held != null || startsCombination) press.onRelease = tap?.takeUnless { it.whileHeld }
        return true
    }

    fun onKeyUp(key: String, deviceId: String? = null): Boolean {
        val press = presses.remove(deviceId to key) ?: return false
        stop(press)
        press.onRelease?.takeIf(isEnabled)?.let { perform(it, deviceId) }
        return true
    }

    /** Ends every press, for when the player will not hear the key being released. */
    fun release() {
        val open = presses.values.toList()
        presses.clear()
        open.forEach(::stop)
    }

    /**
     * The shortcut with most of the keys that are down. Without one for a combination the key works on its own,
     * except with Ctrl, Alt or Cmd: those combinations belong to the system.
     */
    private fun findTrigger(
        key: String,
        deviceId: String?,
        modifiers: Set<String>,
        triggers: List<PlayerShortcutTrigger>,
    ): PlayerShortcutTrigger? {
        val heldKeys = presses.keys.filter { it.first == deviceId }.map { it.second }.asReversed()
        val combinations = buildList {
            add(heldKeys.toSet() + modifiers)
            heldKeys.forEach { add(modifiers + it) }
            add(modifiers)
            if ((modifiers - PlayerShortcutKeys.SHIFT).isEmpty()) add(emptySet())
        }
        return combinations.map { PlayerShortcutTrigger(key, it) }.firstOrNull { candidate ->
            triggers.any { it.copy(isHold = false) == candidate || candidate.startsOff(it) }
        }
    }

    private fun Press.holdAfterDelay(action: PlayerShortcutAction, deviceId: String?) {
        job = scope.launch {
            delay(HOLD_DELAY_MS)
            when {
                !isEnabled(action) -> Unit
                action.whileHeld -> hold(action)
                else -> {
                    onRelease = null
                    perform(action, deviceId)
                    if (action.repeats) {
                        delay(REPEAT_INTERVAL_MS)
                        repeatAction(action, deviceId)
                    }
                }
            }
        }
    }

    private fun Press.hold(action: PlayerShortcutAction) {
        if (!startHold(action)) return
        holding = action
        onRelease = null
    }

    private suspend fun repeatAction(action: PlayerShortcutAction, deviceId: String?) {
        while (true) {
            if (isEnabled(action)) perform(action, deviceId)
            delay(REPEAT_INTERVAL_MS)
        }
    }

    private fun stop(press: Press) {
        press.job?.cancel()
        press.holding?.let(endHold)
    }

    companion object {
        const val HOLD_DELAY_MS = 400L
        const val REPEAT_INTERVAL_MS = 150L
    }
}

/**
 * Hears which shortcut is pressed when one is being chosen: a tap, a hold or a combination. Waits for the
 * release, because a key that is held may still become part of a combination.
 */
internal class PlayerShortcutRecorder(
    private val scope: CoroutineScope,
    private val onRecorded: (PlayerShortcutTrigger) -> Unit,
) {
    private val keysDown = mutableSetOf<Pair<String?, String>>()
    private var pressed: PlayerShortcutTrigger? = null
    private var holdJob: Job? = null

    fun onKeyDown(key: String, deviceId: String?, modifiers: Set<String> = emptySet()) {
        val heldKeys = keysDown.filter { it.first == deviceId }.map { it.second }
        // The key repeats while it is held.
        if (!keysDown.add(deviceId to key)) return
        val trigger = PlayerShortcutTrigger(key, heldKeys.toSet() + modifiers)
        pressed = trigger
        holdJob?.cancel()
        holdJob = scope.launch {
            delay(PlayerShortcutKeyHandler.HOLD_DELAY_MS)
            pressed = trigger.copy(isHold = true)
        }
    }

    fun onKeyUp(key: String, deviceId: String?) {
        if (!keysDown.remove(deviceId to key)) return
        val trigger = pressed?.takeIf { it.key == key } ?: return
        pressed = null
        holdJob?.cancel()
        onRecorded(trigger)
    }

    fun reset() {
        keysDown.clear()
        pressed = null
        holdJob?.cancel()
    }
}
