package com.player.service

import android.content.Context
import android.content.Intent
import android.os.Handler
import android.os.Looper
import androidx.media3.common.util.UnstableApi
import com.player.core.AudioEngine
import com.player.core.PlayerMetadata

/** 进程内的播放服务入口;所有方法必须在主线程调用 */
@UnstableApi
object PlayerHub {
  private const val START_TIMEOUT_MS = 5_000L

  private class Waiter(val onReady: () -> Unit, val onFailure: (Exception) -> Unit) {
    var timeout: Runnable? = null
  }

  private var service: PlaybackService? = null
  private var stopping = false
  private val waiters = mutableListOf<Waiter>()
  private val mainHandler = Handler(Looper.getMainLooper())

  val engine: AudioEngine? get() = service?.engine

  /** 服务是否已创建并可用 */
  val isRunning: Boolean get() = service != null && !stopping

  /** 服务是否处于启动中(已有等待中的调用) */
  val isStarting: Boolean get() = service == null && waiters.isNotEmpty()

  fun updateMetadata(metadata: PlayerMetadata?) {
    service?.updateMetadata(metadata)
  }

  fun start(context: Context, onReady: () -> Unit, onFailure: (Exception) -> Unit = {}) {
    val current = service
    if (current != null && !stopping) {
      onReady()
      return
    }
    addWaiter(context, Waiter(onReady, onFailure))
  }

  /** 等待当前已发起的服务启动完成(不会主动启动服务) */
  fun whenReady(onReady: () -> Unit, onFailure: (Exception) -> Unit = {}) {
    if (service != null) {
      onReady()
      return
    }
    addWaiter(null, Waiter(onReady, onFailure))
  }

  fun stop(context: Context) {
    stopping = true
    failWaiters(IllegalStateException("Playback service was stopped"))
    try {
      context.stopService(Intent(context, PlaybackService::class.java))
    } catch (e: Exception) {
      stopping = false
      throw e
    }
  }

  fun onServiceCreated(created: PlaybackService) {
    if (stopping && waiters.isEmpty()) {
      // stopService 与 onCreate 竞争产生的实例,直接停掉
      stopping = false
      created.stopSelf()
      return
    }
    service = created
    stopping = false
    val pending = waiters.toList()
    waiters.clear()
    pending.forEach { waiter ->
      waiter.timeout?.let { mainHandler.removeCallbacks(it) }
    }
    pending.forEach { it.onReady() }
  }

  fun onServiceDestroyed(destroyed: PlaybackService) {
    if (service === destroyed) service = null
    stopping = false
  }

  private fun addWaiter(context: Context?, waiter: Waiter) {
    waiters.add(waiter)
    val timeout = Runnable {
      if (waiters.remove(waiter)) {
        waiter.onFailure(IllegalStateException("Playback service start timed out"))
      }
    }
    waiter.timeout = timeout
    mainHandler.postDelayed(timeout, START_TIMEOUT_MS)
    if (context == null) return
    try {
      context.startService(Intent(context, PlaybackService::class.java))
    } catch (e: Exception) {
      waiters.remove(waiter)
      mainHandler.removeCallbacks(timeout)
      throw e
    }
  }

  private fun failWaiters(error: Exception) {
    val pending = waiters.toList()
    waiters.clear()
    pending.forEach { waiter ->
      waiter.timeout?.let { mainHandler.removeCallbacks(it) }
    }
    pending.forEach { it.onFailure(error) }
  }
}
