package com.player.core

import androidx.media3.common.ForwardingPlayer
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi

/**
 * 提供给 MediaSession 的播放器:通知栏/蓝牙/媒体按键的操作不会直接作用于播放器,
 * 而是转成 playerAction 事件交给 JS;状态与进度仍然实时读取自底层播放器。
 */
@UnstableApi
class SessionPlayer(
  player: Player,
  private val onAction: (action: String, value: Long?) -> Unit,
) : ForwardingPlayer(player) {
  private val forcedCommands = Player.Commands.Builder()
    .addAll(
      Player.COMMAND_PLAY_PAUSE,
      Player.COMMAND_STOP,
      Player.COMMAND_SEEK_TO_NEXT,
      Player.COMMAND_SEEK_TO_NEXT_MEDIA_ITEM,
      Player.COMMAND_SEEK_TO_PREVIOUS,
      Player.COMMAND_SEEK_TO_PREVIOUS_MEDIA_ITEM,
      Player.COMMAND_SEEK_IN_CURRENT_MEDIA_ITEM,
      Player.COMMAND_SEEK_BACK,
      Player.COMMAND_SEEK_FORWARD,
    )
    .build()

  // 播放队列在 JS 侧,底层只有一个条目,必须强制开放上一首/下一首
  override fun getAvailableCommands(): Player.Commands =
    super.getAvailableCommands().buildUpon().addAll(forcedCommands).build()

  override fun isCommandAvailable(command: Int): Boolean = availableCommands.contains(command)

  override fun play() = onAction(PlayerAction.PLAY, null)

  override fun pause() = onAction(PlayerAction.PAUSE, null)

  override fun setPlayWhenReady(playWhenReady: Boolean) =
    onAction(if (playWhenReady) PlayerAction.PLAY else PlayerAction.PAUSE, null)

  override fun stop() = onAction(PlayerAction.STOP, null)

  override fun seekToNext() = onAction(PlayerAction.NEXT, null)

  override fun seekToNextMediaItem() = onAction(PlayerAction.NEXT, null)

  override fun seekToPrevious() = onAction(PlayerAction.PREVIOUS, null)

  override fun seekToPreviousMediaItem() = onAction(PlayerAction.PREVIOUS, null)

  override fun seekTo(positionMs: Long) = onAction(PlayerAction.SEEK, positionMs)

  override fun seekTo(mediaItemIndex: Int, positionMs: Long) = onAction(PlayerAction.SEEK, positionMs)

  override fun seekBack() = onAction(PlayerAction.SEEK_BACK, seekBackIncrement.takeIf { it > 0 })

  override fun seekForward() = onAction(PlayerAction.SEEK_FORWARD, seekForwardIncrement.takeIf { it > 0 })
}
