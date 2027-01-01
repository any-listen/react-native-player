package com.player

import androidx.media3.common.util.UnstableApi
import com.facebook.react.bridge.Arguments
import com.facebook.react.bridge.Promise
import com.facebook.react.bridge.ReactApplicationContext
import com.facebook.react.bridge.ReadableMap
import com.facebook.react.bridge.UiThreadUtil
import com.player.core.AudioEngine
import com.player.core.PlaybackTimes
import com.player.core.PlayerMetadata
import com.player.core.PlayerOptions
import com.player.core.PlayerStatus
import com.player.core.PlayerStore
import com.player.service.PlayerHub
import java.util.concurrent.CancellationException

@UnstableApi
class PlayerModule(reactContext: ReactApplicationContext) :
  NativePlayerSpec(reactContext) {

  private val store by lazy { PlayerStore(reactApplicationContext) }

  override fun startService(promise: Promise) {
    UiThreadUtil.runOnUiThread {
      try {
        PlayerHub.start(
          reactApplicationContext,
          onReady = { promise.resolve(null) },
          onFailure = { e -> promise.reject("START_SERVICE_FAILED", e) },
        )
      } catch (e: Exception) {
        promise.reject("START_SERVICE_FAILED", e)
      }
    }
  }

  override fun stopService(promise: Promise) {
    UiThreadUtil.runOnUiThread {
      try {
        // 等服务真正销毁(通知已清理、播放器已释放)后再 resolve,避免 JS 立刻结束进程导致清理被中断
        PlayerHub.stop(reactApplicationContext) { promise.resolve(null) }
      } catch (e: Exception) {
        promise.reject("PLAYER_ERROR", e)
      }
    }
  }

  override fun setOptions(opts: ReadableMap, promise: Promise) = onMain(promise) {
    val merged = store.loadOptions().merge(opts)
    persistAndApply(merged)
    null
  }

  override fun setMediaSession(metadata: ReadableMap?, promise: Promise) {
    UiThreadUtil.runOnUiThread {
      try {
        if (metadata == null) {
          store.clearMetadata()
        } else {
          val title = metadata.string("title") ?: throw IllegalArgumentException("metadata.title is required")
          val next = PlayerMetadata(
            title = title,
            artist = metadata.string("artist"),
            album = metadata.string("album"),
            artwork = metadata.string("artwork"),
            lyric = metadata.string("lyric"),
            duration = metadata.number("duration")?.toLong(),
          )
          if (next != store.loadMetadata()) store.saveMetadata(next)
        }
        applyMetadata(promise)
      } catch (e: Exception) {
        promise.reject("PLAYER_ERROR", e)
      }
    }
  }

  /** 以持久化结果为准更新正在运行/启动中的播放服务;服务未启动时仅保留持久化数据 */
  private fun applyMetadata(promise: Promise) {
    val apply = {
      try {
        PlayerHub.updateMetadata(store.loadMetadata())
        promise.resolve(null)
      } catch (e: Exception) {
        promise.reject("PLAYER_ERROR", e)
      }
    }
    when {
      PlayerHub.isRunning -> apply()
      PlayerHub.isStarting -> PlayerHub.whenReady(apply, onFailure = { promise.reject("START_SERVICE_FAILED", it) })
      else -> promise.resolve(null)
    }
  }

  override fun setResource(url: String, promise: Promise) {
    UiThreadUtil.runOnUiThread {
      startServiceThen(promise) { engine ->
        engine.setResource(url)
        promise.resolve(null)
      }
    }
  }

  override fun preload(url: String, promise: Promise) {
    UiThreadUtil.runOnUiThread {
      startServiceThen(promise) { engine ->
        try {
          engine.preload(url) { error ->
            when (error) {
              null -> promise.resolve(null)
              is CancellationException -> promise.reject("PRELOAD_CANCELLED", error)
              else -> promise.reject("PRELOAD_FAILED", error)
            }
          }
        } catch (error: Exception) {
          promise.reject("PRELOAD_FAILED", error)
        }
      }
    }
  }

  override fun play(promise: Promise) = withEngine(promise) { it.play() }

  override fun pause(promise: Promise) = withEngine(promise) { it.pause() }

  override fun stop(promise: Promise) = withEngine(promise) { it.stop() }

  override fun setCurrentTime(timeMs: Double, promise: Promise) = withEngine(promise) { it.seekTo(timeMs.toLong()) }

  override fun getTimes(promise: Promise) = onMain(promise) {
    val times = PlayerHub.engine?.getTimes() ?: PlaybackTimes(0L, 0L, 0L)
    Arguments.createMap().apply {
      putDouble("duration", times.duration.toDouble())
      putDouble("buffered", times.buffered.toDouble())
      putDouble("position", times.position.toDouble())
    }
  }

  override fun getState(promise: Promise) = onMain(promise) { PlayerHub.engine?.state ?: PlayerStatus.NONE }

  override fun setVolume(volume: Double, promise: Promise) = onMain(promise) {
    persistAndApply(store.loadOptions().copy(volume = volume.toFloat().coerceIn(0f, 1f)))
    null
  }

  override fun setMute(mute: Boolean, promise: Promise) = onMain(promise) {
    persistAndApply(store.loadOptions().copy(mute = mute))
    null
  }

  override fun setPlaybackRate(rate: Double, promise: Promise) = onMain(promise) {
    persistAndApply(store.loadOptions().copy(playbackRate = rate.toFloat().coerceIn(0.1f, 4f)))
    null
  }

  private fun persistAndApply(options: PlayerOptions) {
    store.saveOptions(options)
    PlayerHub.engine?.applyOptions(options)
  }

  private fun PlayerOptions.merge(map: ReadableMap): PlayerOptions = copy(
    maxCacheSize = map.number("maxCacheSize")?.toLong()?.coerceIn(0, MAX_CACHE_SIZE_MB) ?: maxCacheSize,
    autoPlay = map.bool("autoPlay") ?: autoPlay,
    handleAudioFocus = map.bool("handleAudioFocus") ?: handleAudioFocus,
    audioOffload = map.bool("audioOffload") ?: audioOffload,
    mute = map.bool("mute") ?: mute,
    volume = map.number("volume")?.toFloat()?.coerceIn(0f, 1f) ?: volume,
    playbackRate = map.number("playbackRate")?.toFloat()?.coerceIn(0.1f, 4f) ?: playbackRate,
  )

  private fun ReadableMap.string(key: String): String? = if (hasKey(key) && !isNull(key)) getString(key) else null

  private fun ReadableMap.number(key: String): Double? =
    if (hasKey(key) && !isNull(key)) getDouble(key).takeIf { it.isFinite() } else null

  private fun ReadableMap.bool(key: String): Boolean? = if (hasKey(key) && !isNull(key)) getBoolean(key) else null

  /** 服务未启动时自动启动,就绪后在主线程回调 engine;启动失败统一 reject START_SERVICE_FAILED */
  private fun startServiceThen(promise: Promise, block: (AudioEngine) -> Unit) {
    try {
      PlayerHub.start(
        reactApplicationContext,
        onReady = {
          val engine = PlayerHub.engine
          if (engine == null) {
            promise.reject("PLAYER_ERROR", IllegalStateException("Playback service is not ready"))
          } else {
            try {
              block(engine)
            } catch (e: Exception) {
              promise.reject("PLAYER_ERROR", e)
            }
          }
        },
        onFailure = { e -> promise.reject("START_SERVICE_FAILED", e) },
      )
    } catch (e: Exception) {
      promise.reject("START_SERVICE_FAILED", e)
    }
  }

  // ExoPlayer 与 MediaSession 都要求在主线程访问
  private fun onMain(promise: Promise, block: () -> Any?) {
    UiThreadUtil.runOnUiThread {
      try {
        promise.resolve(block())
      } catch (e: Exception) {
        promise.reject("PLAYER_ERROR", e)
      }
    }
  }

  /** 服务未启动时直接忽略(与 getTimes/getState 的默认值行为保持一致,不产生未处理的 Promise rejection) */
  private fun withEngine(promise: Promise, block: (AudioEngine) -> Unit) = onMain(promise) {
    PlayerHub.engine?.let(block)
    null
  }

  companion object {
    const val NAME = NativePlayerSpec.NAME
    private const val MAX_CACHE_SIZE_MB = 1024L * 1024L
  }
}
