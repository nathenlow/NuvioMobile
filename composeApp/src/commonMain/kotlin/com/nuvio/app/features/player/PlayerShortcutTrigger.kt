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
) {
    private class Press {
        var job: Job? = null
        /** Done again when the platform repeats the key, but not while [job] is still waiting. */
        var repeating: PlayerShortcutAction? = null
        /** Done when the key is released, unless it was held or used for a combination. */
        var onRelease: PlayerShortcutAction? = null
        var holding: PlayerShortcutAction? = null
    }

    /** In the order in which they went down. */
    private val presses = mutableMapOf<Pair<String?, String>, Press>()

    /**
     * False when the key does nothing here, so the system can use it. [platformRepeats] tells whether more of
     * these follow while the key is held: Android does that for keys, iOS does not.
     */
    fun onKeyDown(
        key: String,
        deviceId: String? = null,
        modifiers: Set<String> = emptySet(),
        platformRepeats: Boolean = !isIos,
    ): Boolean {
        presses[deviceId to key]?.let { press ->
            if (platformRepeats) {
                press.repeat(deviceId)
                return true
            }
            // Not a repeat, so the release was missed.
            presses -= deviceId to key
            stop(press)
        }
        val deviceShortcuts = shortcuts(deviceId)
        val triggers = PlayerShortcutAction.entries.flatMap(deviceShortcuts::keysFor).mapNotNull(PlayerShortcutTrigger::parse)
        val systemModifiers = modifiers - PlayerShortcutKeys.SHIFT
        val downKeys = presses.keys.filter { it.first == deviceId }.map { it.second } + modifiers
        // The shortcut with most of the keys that are down comes first. One without Ctrl, Alt or Cmd does not work together
        // with them: those combinations belong to the system.
        val matches = triggers
            .filter { it.key == key && downKeys.containsAll(it.heldKeys) && it.heldKeys.containsAll(systemModifiers) }
            .map { it.copy(isHold = false) }
            .sortedWith(compareBy({ -it.heldKeys.size }, { -(it.heldKeys.maxOfOrNull(downKeys::indexOf) ?: -1) }))
        val startsCombination = triggers.any { key in it.heldKeys && it.heldKeys.containsAll(systemModifiers) }
        val trigger = matches.firstOrNull()
        if (trigger == null && !startsCombination) return false
        // A combination that is only a hold leaves the tap to a shorter one.
        val tapAction = matches.firstNotNullOfOrNull { deviceShortcuts.actionFor(it.id) }
        val tap = tapAction?.takeIf(isEnabled)
        val held = trigger?.let { deviceShortcuts.actionFor(it.copy(isHold = true).id) }?.takeIf(isEnabled)
        trigger?.heldKeys?.forEach { heldKey ->
            presses[deviceId to heldKey]?.let {
                it.job?.cancel()
                it.onRelease = null
            }
        }
        if (tap == null && held == null && !startsCombination) {
            // Android turns an unused gamepad button into another key, such as B into Back.
            return PlayerShortcutKeys.isGamepadButton(key)
        }

        val press = Press()
        presses[deviceId to key] = press
        when {
            held?.whileHeld == true && tapAction == null && !startsCombination -> press.hold(held)
            held != null -> press.holdAfterDelay(held, deviceId)
            // Has to wait for a combination, but can still repeat once it is held.
            tap?.repeatIntervalMs != null && startsCombination -> press.holdAfterDelay(tap, deviceId)
            tap != null && !startsCombination -> {
                perform(tap, deviceId)
                tap.repeatIntervalMs?.let { interval ->
                    if (platformRepeats) press.repeating = tap
                    else press.job = scope.launch {
                        delay(HOLD_DELAY_MS)
                        repeatAction(tap, interval, deviceId)
                    }
                }
            }
        }
        if (held != null || startsCombination) press.onRelease = tap
        return true
    }

    fun onKeyUp(key: String, deviceId: String? = null): Boolean {
        val press = presses.remove(deviceId to key) ?: return false
        stop(press)
        press.onRelease?.takeIf(isEnabled)?.let { perform(it, deviceId) }
        return true
    }

    fun isDown(key: String, deviceId: String?): Boolean = deviceId to key in presses

    /** Ends every press without its tap action, for when the player will not hear the key being released. */
    fun release() {
        val open = presses.values.toList()
        presses.clear()
        open.forEach(::stop)
    }

    /** The platform may repeat keys much faster than the action should be done. */
    private fun Press.repeat(deviceId: String?) {
        val action = repeating?.takeIf(isEnabled) ?: return
        if (job?.isActive == true) return
        perform(action, deviceId)
        job = scope.launch { delay(action.repeatIntervalMs ?: 0L) }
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
                    action.repeatIntervalMs?.let { interval ->
                        delay(interval)
                        repeatAction(action, interval, deviceId)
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

    private suspend fun repeatAction(action: PlayerShortcutAction, intervalMs: Long, deviceId: String?) {
        while (true) {
            if (isEnabled(action)) perform(action, deviceId)
            delay(intervalMs)
        }
    }

    private fun stop(press: Press) {
        press.job?.cancel()
        press.holding?.let(endHold)
    }

    companion object {
        const val HOLD_DELAY_MS = 400L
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
