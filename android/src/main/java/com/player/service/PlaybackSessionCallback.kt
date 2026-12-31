package com.player.service

import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import android.view.KeyEvent
import androidx.media3.common.C
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.MediaSession
import androidx.media3.session.SessionCommand
import androidx.media3.session.SessionCommands
import androidx.media3.session.SessionResult
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import com.player.core.PlayerAction
import com.player.core.SessionPlayer

@UnstableApi
internal class PlaybackSessionCallback(
  private val onAction: (action: String, value: Long?) -> Unit,
) : MediaSession.Callback {
  private var pendingPlayState: Boolean? = null
  private var pendingPlayStateAt = 0L

  override fun onConnectAsync(
    session: MediaSession,
    controller: MediaSession.ControllerInfo,
  ): ListenableFuture<MediaSession.ConnectionResult> {
    val defaultCommands = if (controller.isTrusted) {
      MediaSession.ConnectionResult.DEFAULT_SESSION_COMMANDS
    } else {
      MediaSession.ConnectionResult.DEFAULT_UNTRUSTED_SESSION_COMMANDS
    }
    val sessionCommands = SessionCommands.Builder()
      .addSessionCommands(defaultCommands.commands)
      .add(placeholderCommand)
      .add(exitCommand)
      .build()
    return Futures.immediateFuture(
      MediaSession.ConnectionResult.AcceptedResultBuilder(session, controller)
        .setAvailableSessionCommands(sessionCommands)
        .build(),
    )
  }

  override fun onCustomCommand(
    session: MediaSession,
    controller: MediaSession.ControllerInfo,
    customCommand: SessionCommand,
    args: Bundle,
  ): ListenableFuture<SessionResult> {
    if (customCommand.customAction == PlayerNotificationProvider.PLACEHOLDER_ACTION) {
      return Futures.immediateFuture(SessionResult(SessionResult.RESULT_SUCCESS))
    }
    if (customCommand.customAction == PlayerAction.EXIT) {
      onAction(PlayerAction.EXIT, null)
      return Futures.immediateFuture(SessionResult(SessionResult.RESULT_SUCCESS))
    }
    return super.onCustomCommand(session, controller, customCommand, args)
  }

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
    val isHandledKey = when (event.keyCode) {
      KeyEvent.KEYCODE_MEDIA_PLAY,
      KeyEvent.KEYCODE_MEDIA_PAUSE,
      KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE,
      KeyEvent.KEYCODE_HEADSETHOOK,
      KeyEvent.KEYCODE_MEDIA_NEXT,
      KeyEvent.KEYCODE_MEDIA_PREVIOUS,
      KeyEvent.KEYCODE_MEDIA_STOP -> true
      else -> false
    }
    if (!isHandledKey) return false
    // 忽略长按产生的重复事件,避免重复触发 play/pause 等动作
    if (event.action != KeyEvent.ACTION_DOWN || event.repeatCount > 0) return true
    val player = session.player as? SessionPlayer ?: return false
    when (event.keyCode) {
      KeyEvent.KEYCODE_MEDIA_PLAY -> dispatchPlay(player, true)
      KeyEvent.KEYCODE_MEDIA_PAUSE -> dispatchPlay(player, false)
      KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE,
      KeyEvent.KEYCODE_HEADSETHOOK -> dispatchPlay(player, !effectivePlaybackRequested(player))
      KeyEvent.KEYCODE_MEDIA_NEXT -> player.seekToNext()
      KeyEvent.KEYCODE_MEDIA_PREVIOUS -> player.seekToPrevious()
      KeyEvent.KEYCODE_MEDIA_STOP -> {
        pendingPlayState = false
        pendingPlayStateAt = SystemClock.elapsedRealtime()
        player.stop()
      }
    }
    return true
  }

  private fun dispatchPlay(player: SessionPlayer, play: Boolean) {
    pendingPlayState = play
    pendingPlayStateAt = SystemClock.elapsedRealtime()
    if (play) player.play() else player.pause()
  }

  /**
   * 播放状态由 JS 侧异步处理,按键与 JS 回调 native 之间存在时间差;
   * 在这段时间内以上一次请求的状态为准进行翻转,避免快速连按产生两个相同动作。
   */
  private fun effectivePlaybackRequested(player: SessionPlayer): Boolean {
    val pending = pendingPlayState
    if (pending != null) {
      val resolved = player.playWhenReady == pending
      val timedOut = SystemClock.elapsedRealtime() - pendingPlayStateAt > PLAY_TOGGLE_TIMEOUT_MS
      if (resolved || timedOut) {
        pendingPlayState = null
      } else {
        return pending
      }
    }
    return player.playWhenReady &&
      player.playbackSuppressionReason == Player.PLAYBACK_SUPPRESSION_REASON_NONE &&
      player.playbackState != Player.STATE_IDLE &&
      player.playbackState != Player.STATE_ENDED
  }

  /**
   * 播放队列由 JS 侧管理,这里无法同步提供条目,所以返回空列表;
   * 空播放器收到播放请求时 Media3 之后仍会调用 [SessionPlayer.play],由 playerAction 事件让 JS 恢复队列
   */
  override fun onPlaybackResumption(
    mediaSession: MediaSession,
    controller: MediaSession.ControllerInfo,
    isForPlayback: Boolean,
  ): ListenableFuture<MediaSession.MediaItemsWithStartPosition> =
    Futures.immediateFuture(
      MediaSession.MediaItemsWithStartPosition(emptyList(), C.INDEX_UNSET, C.TIME_UNSET),
    )

  private companion object {
    private const val PLAY_TOGGLE_TIMEOUT_MS = 1_500L
    private val placeholderCommand =
      SessionCommand(PlayerNotificationProvider.PLACEHOLDER_ACTION, Bundle.EMPTY)
    private val exitCommand = SessionCommand(PlayerAction.EXIT, Bundle.EMPTY)
  }
}
