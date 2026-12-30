package com.nuvio.app.features.player

import androidx.compose.foundation.focusable
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged

private const val FOCUS_ATTEMPTS = 30

/**
 * Makes this the target of key presses, and takes the focus back when nothing in it has it any more. Asks
 * more than once, because a dialog that has just opened may refuse the first time. Key modifiers go before it.
 */
@Composable
internal fun Modifier.keepsKeyboardFocus(active: Boolean = true): Modifier {
    val focusRequester = remember { FocusRequester() }
    var hasFocus by remember { mutableStateOf(false) }
    LaunchedEffect(active, hasFocus) {
        if (!active) return@LaunchedEffect
        repeat(FOCUS_ATTEMPTS) {
            if (hasFocus) return@LaunchedEffect
            focusRequester.requestFocus()
            withFrameNanos {}
        }
    }
    return this
        .onFocusChanged { hasFocus = it.hasFocus }
        .focusRequester(focusRequester)
        .focusable()
}

/** Makes the platform send key presses to the view this is in, while [active]. */
@Composable
internal expect fun ReceiveKeyPresses(active: Boolean)
