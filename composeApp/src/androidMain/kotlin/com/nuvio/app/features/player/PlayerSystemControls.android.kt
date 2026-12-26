package com.nuvio.app.features.player

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.media.AudioManager
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.ContextCompat

/**
 * Sends requests from the notification, lock screen, headset and PiP to the player screen, which
 * keeps its play state in step. Each request runs its fallback while no screen handles it.
 */
internal class PlayerSystemControls : PlayerSystemControlSource {
    private var handler: PlayerSystemControlHandler? = null

    override val keepsPlaybackInBackground: Boolean = false

    override fun setSystemControlHandler(handler: PlayerSystemControlHandler?) {
        this.handler = handler
    }

    fun setPlaying(playing: Boolean, fallback: () -> Unit) {
        if (handler?.handleSetPlaying(playing) != true) fallback()
    }

    fun seekTo(positionMs: Long, fallback: () -> Unit) {
        if (handler?.handleSeekTo(positionMs) != true) fallback()
    }

    fun seekBy(offsetMs: Long, fallback: () -> Unit) {
        if (handler?.handleSeekBy(offsetMs) != true) fallback()
    }
}

/** Calls [onNoisy] when headphones are unplugged or Bluetooth drops, before sound moves to the speaker. */
@Composable
internal fun PauseWhenAudioBecomesNoisy(player: Any?, onNoisy: () -> Unit) {
    val context = LocalContext.current.applicationContext
    val latestOnNoisy by rememberUpdatedState(onNoisy)
    DisposableEffect(context, player) {
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context?, intent: Intent?) = latestOnNoisy()
        }
        ContextCompat.registerReceiver(
            context,
            receiver,
            IntentFilter(AudioManager.ACTION_AUDIO_BECOMING_NOISY),
            ContextCompat.RECEIVER_NOT_EXPORTED,
        )
        onDispose { context.unregisterReceiver(receiver) }
    }
}
