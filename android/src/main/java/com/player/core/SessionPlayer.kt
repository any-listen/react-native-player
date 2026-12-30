package com.player.core

import androidx.media3.common.C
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
  // 只读命令供 MediaSession 与系统控制器读取状态/时间线/元数据;
  // 会改变底层播放器状态的命令只暴露会转成 playerAction 的那些,避免绕过 JS 侧队列与状态管理
  private val allowedCommands = Player.Commands.Builder()
    .addAllReadOnlyCommands()
    .addAll(
      Player.COMMAND_PLAY_PAUSE,
      Player.COMMAND_STOP,
      Player.COMMAND_SEEK_TO_DEFAULT_POSITION,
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
  override fun getAvailableCommands(): Player.Commands = allowedCommands

  override fun isCommandAvailable(command: Int): Boolean = allowedCommands.contains(command)

  override fun play() = onAction(PlayerAction.PLAY, null)

  override fun pause() = onAction(PlayerAction.PAUSE, null)

  override fun setPlayWhenReady(playWhenReady: Boolean) =
    onAction(if (playWhenReady) PlayerAction.PLAY else PlayerAction.PAUSE, null)

  override fun stop() = onAction(PlayerAction.STOP, null)

  override fun seekToNext() = onAction(PlayerAction.NEXT, null)

  override fun seekToNextMediaItem() = onAction(PlayerAction.NEXT, null)

  override fun seekToPrevious() = onAction(PlayerAction.PREVIOUS, null)

  override fun seekToPreviousMediaItem() = onAction(PlayerAction.PREVIOUS, null)

  override fun seekTo(positionMs: Long) = onAction(PlayerAction.SEEK, normalizePosition(positionMs))

  override fun seekTo(mediaItemIndex: Int, positionMs: Long) =
    onAction(PlayerAction.SEEK, normalizePosition(positionMs))

  override fun seekToDefaultPosition() = onAction(PlayerAction.SEEK, 0L)

  override fun seekToDefaultPosition(mediaItemIndex: Int) = onAction(PlayerAction.SEEK, 0L)

  override fun seekBack() = onAction(PlayerAction.SEEK_BACK, seekBackIncrement.takeIf { it > 0 })

  override fun seekForward() = onAction(PlayerAction.SEEK_FORWARD, seekForwardIncrement.takeIf { it > 0 })

  private fun normalizePosition(positionMs: Long): Long = if (positionMs == C.TIME_UNSET) 0L else positionMs
}
