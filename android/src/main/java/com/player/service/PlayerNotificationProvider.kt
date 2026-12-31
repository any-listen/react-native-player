package com.player.service

import android.content.Context
import android.os.Bundle
import androidx.media3.common.MediaMetadata
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.CommandButton
import androidx.media3.session.DefaultMediaNotificationProvider
import androidx.media3.session.MediaSession
import androidx.media3.session.SessionCommand
import com.google.common.collect.ImmutableList
import com.player.R
import com.player.core.AudioEngine
import com.player.core.PlayerAction

/** 有歌词时在通知栏用歌词替换副标题 */
@UnstableApi
class PlayerNotificationProvider(context: Context) : DefaultMediaNotificationProvider(context) {
  init {
    // 通知栏/状态栏使用 App 的 logo 作为小图标
    setSmallIcon(R.drawable.logo)
  }

  override fun getNotificationContentText(metadata: MediaMetadata): CharSequence? =
    metadata.extras?.getString(AudioEngine.KEY_LYRIC)?.takeIf { it.isNotBlank() }
      ?: super.getNotificationContentText(metadata)

  /** 把退出按钮插到播放/暂停按钮之后 */
  override fun getMediaButtons(
    session: MediaSession,
    playerCommands: Player.Commands,
    mediaButtonPreferences: ImmutableList<CommandButton>,
    showPauseButton: Boolean,
  ): ImmutableList<CommandButton> {
    val buttons = super.getMediaButtons(session, playerCommands, mediaButtonPreferences, showPauseButton)
      .filterNot {
        it.sessionCommand?.customAction == PlayerAction.EXIT ||
          it.sessionCommand?.customAction == PLACEHOLDER_ACTION
      }
    val playPauseIndex = buttons.indexOfFirst { it.playerCommand == Player.COMMAND_PLAY_PAUSE }
    val exitButton = createExitButton()
    if (playPauseIndex < 0) {
      return ImmutableList.builder<CommandButton>().addAll(buttons).add(exitButton).build()
    }
    return ImmutableList.builder<CommandButton>()
      .addAll(buttons.subList(0, playPauseIndex + 1))
      .add(exitButton)
      .addAll(buttons.subList(playPauseIndex + 1, buttons.size))
      .build()
  }

  companion object {
    /** 占位 action,用于让退出按钮落到第二个自定义槽位(Android 17 上为最右侧) */
    internal const val PLACEHOLDER_ACTION = "placeholder"

    /** 透明占位按钮,点击时不执行任何操作 */
    internal fun createPlaceholderButton(): CommandButton = CommandButton.Builder(CommandButton.ICON_UNDEFINED)
      .setCustomIconResId(R.drawable.ic_placeholder_action)
      .setSessionCommand(SessionCommand(PLACEHOLDER_ACTION, Bundle.EMPTY))
      .setDisplayName(" ")
      .build()

    /** 通知栏退出按钮,复用系统停止图标,点击后由 MediaSession 转为 exit playerAction 事件 */
    fun createExitButton(): CommandButton = CommandButton.Builder(CommandButton.ICON_STOP)
      .setSessionCommand(SessionCommand(PlayerAction.EXIT, Bundle.EMPTY))
      .setDisplayName("Exit")
      .build()
  }
}
