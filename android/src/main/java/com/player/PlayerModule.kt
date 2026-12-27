package com.player

import androidx.media3.common.util.UnstableApi
import com.facebook.react.bridge.Arguments
import com.facebook.react.bridge.Promise
import com.facebook.react.bridge.ReactApplicationContext
import com.facebook.react.bridge.ReadableMap
import com.facebook.react.bridge.UiThreadUtil
import com.player.core.AudioEngine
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
      val ready: () -> Unit = { promise.resolve(null) }
      try {
        PlayerHub.start(reactApplicationContext, ready)
      } catch (e: Exception) {
        promise.reject("START_SERVICE_FAILED", e)
      }
    }
  }

  override fun stopService(promise: Promise) = onMain(promise) {
    PlayerHub.stop(reactApplicationContext)
    null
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
          if (store.loadMetadata() != null) {
            store.clearMetadata()
            PlayerHub.updateMetadata(null)
          }
          promise.resolve(null)
          return@runOnUiThread
        }
        val title = metadata.string("title") ?: throw IllegalArgumentException("metadata.title is required")
        val next = PlayerMetadata(
          title = title,
          artist = metadata.string("artist"),
          album = metadata.string("album"),
          artwork = metadata.string("artwork"),
          lyric = metadata.string("lyric"),
          duration = metadata.number("duration")?.toLong(),
          position = metadata.number("position")?.toLong(),
        )
        val changed = !next.sameAs(store.loadMetadata())
        if (changed) store.saveMetadata(next)
        // 服务未启动时自动启动;服务创建时会读取刚保存的元数据
        startServiceThen(promise) {
          if (changed) PlayerHub.updateMetadata(next)
          promise.resolve(null)
        }
      } catch (e: Exception) {
        promise.reject("PLAYER_ERROR", e)
      }
    }
  }

  override fun setResource(url: String, promise: Promise) {
    UiThreadUtil.runOnUiThread {
      startServiceThen(promise) { engine ->
        try {
          engine.setResource(url)
          promise.resolve(null)
        } catch (e: Exception) {
          promise.reject("PLAYER_ERROR", e)
        }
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
    val (duration, buffered, position) = PlayerHub.engine?.getTimes() ?: Triple(0L, 0L, 0L)
    Arguments.createMap().apply {
      putDouble("duration", duration.toDouble())
      putDouble("buffered", buffered.toDouble())
      putDouble("position", position.toDouble())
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
      PlayerHub.start(reactApplicationContext) {
        val engine = PlayerHub.engine
        if (engine == null) {
          promise.reject("PLAYER_ERROR", IllegalStateException("Playback service is not ready"))
        } else {
          block(engine)
        }
      }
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

  private fun withEngine(promise: Promise, block: (AudioEngine) -> Unit) = onMain(promise) {
    val engine = PlayerHub.engine ?: throw IllegalStateException("Playback service is not started")
    block(engine)
    null
  }

  companion object {
    const val NAME = NativePlayerSpec.NAME
    private const val MAX_CACHE_SIZE_MB = 1024L * 1024L
  }
}
