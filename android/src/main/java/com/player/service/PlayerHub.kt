package com.player.service

import android.content.Context
import android.content.Intent
import androidx.media3.common.util.UnstableApi
import com.player.core.AudioEngine
import com.player.core.PlayerMetadata

/** 进程内的播放服务入口;所有方法必须在主线程调用 */
@UnstableApi
object PlayerHub {
  private var service: PlaybackService? = null
  private val waiters = mutableListOf<() -> Unit>()

  val engine: AudioEngine? get() = service?.engine

  fun updateMetadata(metadata: PlayerMetadata?) {
    service?.updateMetadata(metadata)
  }

  fun start(context: Context, onReady: () -> Unit) {
    if (service != null) {
      onReady()
      return
    }
    waiters.add(onReady)
    try {
      context.startService(Intent(context, PlaybackService::class.java))
    } catch (e: Exception) {
      waiters.remove(onReady)
      throw e
    }
  }

  fun stop(context: Context) {
    context.stopService(Intent(context, PlaybackService::class.java))
  }

  fun onServiceCreated(created: PlaybackService) {
    service = created
    val pending = waiters.toList()
    waiters.clear()
    pending.forEach { it() }
  }

  fun onServiceDestroyed(destroyed: PlaybackService) {
    if (service === destroyed) service = null
  }
}
