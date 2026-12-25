package com.player.service

import android.content.Context
import androidx.media3.common.MediaMetadata
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.DefaultMediaNotificationProvider
import com.player.core.AudioEngine

/** 有歌词时在通知栏用歌词替换副标题 */
@UnstableApi
class PlayerNotificationProvider(context: Context) : DefaultMediaNotificationProvider(context) {
  override fun getNotificationContentText(metadata: MediaMetadata): CharSequence? =
    metadata.extras?.getString(AudioEngine.KEY_LYRIC)?.takeIf { it.isNotBlank() }
      ?: super.getNotificationContentText(metadata)
}
