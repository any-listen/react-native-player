package com.player.service

import android.content.Intent
import android.os.Build
import android.view.KeyEvent
import androidx.media3.common.C
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.MediaSession
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import com.player.core.SessionPlayer

@UnstableApi
internal class PlaybackSessionCallback : MediaSession.Callback {
  override fun onMediaButtonEvent(
    session: MediaSession,
    controllerInfo: MediaSession.ControllerInfo,
    intent: Intent,
  ): Boolean {
    if (intent.action != Intent.ACTION_MEDIA_BUTTON) return false
    val event = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
      intent.getParcelableExtra(Intent.EXTRA_KEY_EVENT, KeyEvent::class.java)
    } else {
      @Suppress("DEPRECATION")
      intent.getParcelableExtra(Intent.EXTRA_KEY_EVENT)
    } ?: return false
    if (event.action != KeyEvent.ACTION_DOWN) return true
    val player = session.player as? SessionPlayer ?: return false
    when (event.keyCode) {
      KeyEvent.KEYCODE_MEDIA_PLAY -> player.play()
      KeyEvent.KEYCODE_MEDIA_PAUSE -> player.pause()
      KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE,
      KeyEvent.KEYCODE_HEADSETHOOK ->
        if (player.isPlaying || player.isPlaybackRequested()) player.pause() else player.play()
      KeyEvent.KEYCODE_MEDIA_NEXT -> player.seekToNext()
      KeyEvent.KEYCODE_MEDIA_PREVIOUS -> player.seekToPrevious()
      KeyEvent.KEYCODE_MEDIA_STOP -> player.stop()
      else -> return false
    }
    return true
  }

  private fun Player.isPlaybackRequested(): Boolean =
    playWhenReady && playbackState != Player.STATE_IDLE && playbackState != Player.STATE_ENDED

  override fun onPlaybackResumption(
    mediaSession: MediaSession,
    controller: MediaSession.ControllerInfo,
    isForPlayback: Boolean,
  ): ListenableFuture<MediaSession.MediaItemsWithStartPosition> =
    Futures.immediateFuture(
      MediaSession.MediaItemsWithStartPosition(emptyList(), C.INDEX_UNSET, C.TIME_UNSET),
    )
}
