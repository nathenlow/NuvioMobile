package com.nuvio.app.features.player

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.uikit.LocalUIView
import kotlinx.coroutines.delay

private const val CLAIM_ATTEMPTS = 20
private const val CLAIM_INTERVAL_MS = 100L

/**
 * Compose only claims key presses when no other view has them, but another screen, such as the profile
 * picker, may still hold on to them. Repeats this while the screen is opening.
 */
@Composable
internal actual fun ReceiveKeyPresses(active: Boolean) {
    val view = LocalUIView.current
    LaunchedEffect(view, active) {
        if (!active) return@LaunchedEffect
        repeat(CLAIM_ATTEMPTS) {
            if (view.window != null && !view.isFirstResponder()) view.becomeFirstResponder()
            delay(CLAIM_INTERVAL_MS)
        }
    }
}
