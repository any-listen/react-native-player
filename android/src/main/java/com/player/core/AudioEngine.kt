package com.player.core

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.util.Log
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.TrackSelectionParameters.AudioOffloadPreferences
import androidx.media3.common.util.UnstableApi
import androidx.media3.database.StandaloneDatabaseProvider
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.cache.CacheDataSource
import androidx.media3.datasource.cache.LeastRecentlyUsedCacheEvictor
import androidx.media3.datasource.cache.SimpleCache
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.util.concurrent.Callable
import java.util.concurrent.CancellationException
import java.util.concurrent.Executors
import java.util.concurrent.Future
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

data class PlaybackTimes(val duration: Long, val buffered: Long, val position: Long)

@UnstableApi
private object PlayerCache {
  private const val TAG = "PlayerCache"
  private const val CACHE_DIR_NAME = "player-cache"

  data class Handle(val cache: SimpleCache, val capacityBytes: Long)

  private var instance: SimpleCache? = null
  private var capacity = 0L
  private var references = 0
  private var databaseProvider: StandaloneDatabaseProvider? = null

  @Synchronized
  fun acquire(context: Context, size: Long): Handle {
    val existing = instance
    if (existing != null) {
      // 旧服务的缓存释放可能尚未完成,沿用旧实例,避免在同一缓存目录上重复创建导致崩溃
      if (size != capacity) {
        Log.w(TAG, "Reusing closing player cache with capacity=$capacity, requested=$size")
      }
      references++
      return Handle(existing, capacity)
    }
    val provider = databaseProvider
      ?: StandaloneDatabaseProvider(context.applicationContext).also { databaseProvider = it }
    val created = SimpleCache(
      File(context.cacheDir, CACHE_DIR_NAME),
      LeastRecentlyUsedCacheEvictor(size),
      provider,
    )
    instance = created
    capacity = size
    references = 1
    return Handle(created, size)
  }

  @Synchronized
  fun release(handle: Handle) {
    check(handle.cache === instance && references > 0)
    references--
    if (references == 0) {
      handle.cache.release()
      instance = null
      capacity = 0
    }
  }
}

/** 只负责播放单个资源;队列与播放状态的管理都在 JS 侧。必须在主线程使用。 */
@UnstableApi
class AudioEngine(
  context: Context,
  options: PlayerOptions,
  private var metadata: PlayerMetadata?,
  private val emit: (event: String, data: Bundle) -> Unit,
) {
  private val appContext = context.applicationContext
  private val cacheBytes = options.maxCacheSize.coerceAtLeast(0L) * BYTES_PER_MB

  /** 下载封面原图用;缩放后的结果再写入与音频共用的 SimpleCache,计入 maxCacheSize 配额 */
  private val artworkHttpFactory: DataSource.Factory = DefaultHttpDataSource.Factory()
    .setAllowCrossProtocolRedirects(true)
    .setConnectTimeoutMs(10_000)
    .setReadTimeoutMs(15_000)

  val player: ExoPlayer

  private var hasResource = false
  private var connecting = false
  private var autoPlay = options.autoPlay
  private var userPaused = false
  private var wasPlayed = false
  private var lastState = PlayerStatus.NONE
  @Volatile
  private var released = false
  private var audioFocusPaused = false
  private var audioFocusPauseTransient = false
  private var currentUrl = ""
  private var refreshCount = 0
  private var genreToken: String? = null
  private var currentOptions: PlayerOptions? = null

  private val mainHandler = Handler(Looper.getMainLooper())
  private val preloadExecutor = Executors.newSingleThreadExecutor()
  private val cacheExecutor = Executors.newSingleThreadExecutor()
  private val cacheFuture: Future<PlayerCache.Handle?>
  private class PreloadTask(val complete: (Exception?) -> Unit) {
    val cancelled = AtomicBoolean(false)
  }
  private var preloadTask: PreloadTask? = null
  private val artworkExecutor = Executors.newSingleThreadExecutor()
  private var artworkUrl: String? = null
  private var artworkData: ByteArray? = null

  val state: String get() = lastState

  private val listener = object : Player.Listener {
    override fun onPlaybackStateChanged(playbackState: Int) {
      if (playbackState == Player.STATE_ENDED) pauseAfterEnded()
      refreshState()
    }

    override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
      if (!playWhenReady && reason == Player.PLAY_WHEN_READY_CHANGE_REASON_AUDIO_FOCUS_LOSS) {
        markAudioFocusPaused()
      } else {
        checkAudioFocusResumed()
      }
      refreshState()
    }

    override fun onPlaybackSuppressionReasonChanged(playbackSuppressionReason: Int) {
      if (playbackSuppressionReason == Player.PLAYBACK_SUPPRESSION_REASON_TRANSIENT_AUDIO_FOCUS_LOSS) {
        markAudioFocusPaused()
      } else {
        checkAudioFocusResumed()
      }
      refreshState()
    }

    override fun onPlayerError(error: PlaybackException) {
      connecting = false
      emit(
        PlayerEventType.ERROR,
        Bundle().apply {
          putString("code", error.errorCodeName)
          putString("message", error.message ?: "")
        },
      )
      refreshState()
    }
  }

  init {
    // SimpleCache 初始化会扫描缓存目录与数据库,放到后台线程执行,避免阻塞主线程/服务创建
    val cacheInit = Callable<PlayerCache.Handle?> {
      if (released || cacheBytes <= 0) return@Callable null
      val handle = PlayerCache.acquire(appContext, cacheBytes)
      if (released) {
        PlayerCache.release(handle)
        null
      } else {
        handle
      }
    }
    cacheFuture = cacheExecutor.submit(cacheInit)
    cacheExecutor.shutdown()

    val http = DefaultHttpDataSource.Factory().setAllowCrossProtocolRedirects(true)
    // 实际加载时再获取缓存(此时已在 ExoPlayer 的加载线程中),避免在服务创建时同步初始化缓存
    val dataSourceFactory = object : DataSource.Factory {
      override fun createDataSource(): DataSource {
        val activeCache = cache()
        val upstream: DataSource.Factory = if (activeCache == null) {
          http
        } else {
          CacheDataSource.Factory()
            .setCache(activeCache)
            .setUpstreamDataSourceFactory(http)
            .setFlags(CacheDataSource.FLAG_IGNORE_CACHE_ON_ERROR)
        }
        // DefaultDataSource 仅把 http(s) 交给 upstream,本地文件不会进入缓存
        return DefaultDataSource.Factory(appContext, upstream).createDataSource()
      }
    }

    player = ExoPlayer.Builder(context)
      .setMediaSourceFactory(DefaultMediaSourceFactory(dataSourceFactory))
      // 默认只缓冲 50 秒,放大缓冲上限让整首歌尽快加载完并写入缓存,减少只缓存部分的情况
      .setLoadControl(
        DefaultLoadControl.Builder()
          .setBufferDurationsMs(DEFAULT_MIN_BUFFER_MS, MAX_BUFFER_MS, 1_000, 2_000)
          .setTargetBufferBytes(MAX_BUFFER_BYTES)
          .build(),
      )
      .setHandleAudioBecomingNoisy(true)
      .setWakeMode(C.WAKE_MODE_NETWORK)
      .build()
    applyOptions(options)
    player.addListener(listener)
    loadArtwork(metadata?.artwork)
    applyMetadataToItem()
  }

  /** 获取缓存句柄(可能阻塞等待初始化完成),只能在后台线程调用 */
  private fun cacheHandle(): PlayerCache.Handle? = try {
    cacheFuture.get()
  } catch (_: Exception) {
    null
  }

  /** 当前缓存实例(可能阻塞等待初始化完成),只能在后台线程调用 */
  private fun cache(): SimpleCache? = cacheHandle()?.cache

  fun applyOptions(options: PlayerOptions) {
    val previous = currentOptions
    currentOptions = options
    autoPlay = options.autoPlay
    if (previous == null || previous.handleAudioFocus != options.handleAudioFocus) {
      player.setAudioAttributes(
        AudioAttributes.Builder().setUsage(C.USAGE_MEDIA).setContentType(C.AUDIO_CONTENT_TYPE_MUSIC).build(),
        options.handleAudioFocus,
      )
    }
    val volume = options.volume.takeIf { it.isFinite() }?.coerceIn(0f, 1f) ?: 1f
    val playbackRate = options.playbackRate.takeIf { it.isFinite() }?.coerceIn(0.1f, 4f) ?: 1f
    if (previous == null || previous.audioOffload != options.audioOffload || previous.playbackRate != options.playbackRate) {
      // 只有需要变速播放时才要求设备支持变速卸载,避免播放速率为 1 时也被禁用 offload
      val offload = AudioOffloadPreferences.Builder()
        .setAudioOffloadMode(
          if (options.audioOffload) {
            AudioOffloadPreferences.AUDIO_OFFLOAD_MODE_ENABLED
          } else {
            AudioOffloadPreferences.AUDIO_OFFLOAD_MODE_DISABLED
          },
        )
        .setIsSpeedChangeSupportRequired(playbackRate != 1f)
        .build()
      player.trackSelectionParameters =
        player.trackSelectionParameters.buildUpon().setAudioOffloadPreferences(offload).build()
    }
    if (previous == null || previous.playbackRate != options.playbackRate) {
      player.setPlaybackSpeed(playbackRate)
    }
    if (previous == null || previous.mute != options.mute || previous.volume != options.volume) {
      player.volume = if (options.mute) 0f else volume
    }
  }

  fun setResource(url: String) {
    hasResource = true
    connecting = true
    userPaused = false
    wasPlayed = false
    clearAudioFocusPause()
    currentUrl = url
    refreshCount = 0
    genreToken = null
    // 切换资源期间移除监听,避免旧资源的 READY/播放状态参与新资源的状态计算(并提前把 connecting 清掉)
    player.removeListener(listener)
    try {
      player.playWhenReady = false
      player.setMediaItem(buildItem(url))
      player.prepare()
      if (autoPlay) {
        player.play()
      }
    } finally {
      player.addListener(listener)
    }
    refreshState()
  }

  fun preload(url: String, complete: (Exception?) -> Unit) {
    check(!released) { "Player is released" }
    cancelPreload("Preload was replaced by a newer request")
    val uri = Uri.parse(url)
    require(uri.scheme.equals("http", ignoreCase = true) || uri.scheme.equals("https", ignoreCase = true)) {
      "Preload requires an HTTP(S) URL"
    }
    require(!uri.host.isNullOrBlank()) { "Preload URL must include a host" }
    check(cacheBytes > 0) { "Preload requires a nonzero maxCacheSize when the service starts" }
    val task = PreloadTask(complete)
    preloadTask = task
    preloadExecutor.execute {
      val error = try {
        if (!task.cancelled.get()) {
          val handle = cacheHandle()
            ?: throw IllegalStateException("Preload requires a nonzero maxCacheSize when the service starts")
          // 使用实际缓存容量计算上限,兼容旧缓存尚未释放被复用时容量与当前设置不一致的情况
          val limit = minOf(handle.capacityBytes / 2, MAX_PRELOAD_BYTES)
          check(limit > 0) { "Cache size is too small to preload" }
          val source = CacheDataSource.Factory()
            .setCache(handle.cache)
            .setUpstreamDataSourceFactory(DefaultHttpDataSource.Factory().setAllowCrossProtocolRedirects(true))
            .createDataSourceForDownloading()
          try {
            source.open(DataSpec.Builder().setUri(uri).setLength(limit).build())
            val buffer = ByteArray(64 * 1024)
            var remaining = limit
            while (remaining > 0 && !task.cancelled.get()) {
              val bytesRead = source.read(buffer, 0, minOf(buffer.size.toLong(), remaining).toInt())
              // 包含 C.RESULT_END_OF_INPUT(-1),同时避免返回 0 时陷入死循环
              if (bytesRead <= 0) break
              remaining -= bytesRead
            }
          } finally {
            source.close()
          }
        }
        null
      } catch (exception: Exception) {
        exception
      }
      mainHandler.post {
        if (preloadTask === task) {
          preloadTask = null
          task.complete(error)
        }
      }
    }
  }

  private fun cancelPreload(message: String) {
    val task = preloadTask ?: return
    preloadTask = null
    task.cancelled.set(true)
    task.complete(CancellationException(message))
  }

  fun play() {
    if (!hasResource) return
    userPaused = false
    when (player.playbackState) {
      Player.STATE_IDLE -> player.prepare()
      Player.STATE_ENDED -> player.seekToDefaultPosition()
    }
    player.play()
    refreshState()
  }

  fun pause() {
    userPaused = true
    clearAudioFocusPause()
    player.pause()
    refreshState()
  }

  fun stop() {
    connecting = false
    clearAudioFocusPause()
    player.stop()
    refreshState()
  }

  fun seekTo(positionMs: Long) {
    if (hasResource) player.seekTo(positionMs.coerceAtLeast(0))
  }

  fun getTimes(): PlaybackTimes {
    val duration = player.duration.takeIf { it != C.TIME_UNSET && it > 0 } ?: 0L
    return PlaybackTimes(
      duration = duration,
      buffered = player.bufferedPosition.coerceAtLeast(0L),
      position = player.currentPosition.coerceAtLeast(0L),
    )
  }

  /** 已有资源时原位更新元数据,不会打断播放 */
  fun updateMetadata(newMetadata: PlayerMetadata?) {
    metadata = newMetadata
    loadArtwork(newMetadata?.artwork)
    applyMetadataToItem()
  }

  /**
   * 主动重新推送媒体会话元数据。
   *
   * 蓝牙车机在播放开始后才连接时,系统蓝牙栈不会主动把已缓存的歌曲信息重新下发给车机,
   * 需要制造一次蓝牙可见的元数据变化(不可见的 genre 标记 + mediaId 变化)来触发 TRACK_CHANGED。
   * 仅修改 MediaItem,ExoPlayer 会原地更新而不会重建播放源。
   */
  fun refreshSessionMetadata() {
    if (released) return
    val meta = metadata ?: return
    val item = player.currentMediaItem ?: return
    val index = player.currentMediaItemIndex
    if (index == C.INDEX_UNSET) return
    refreshCount++
    genreToken = if (refreshCount % 2 == 0) GENRE_TOKEN_B else GENRE_TOKEN_A
    player.replaceMediaItem(
      index,
      item.buildUpon()
        .setMediaId(buildMediaId(currentUrl))
        .setMediaMetadata(buildMediaMetadata(meta))
        .build(),
    )
  }

  /** 播放结束后同步暂停状态(playWhenReady=false),与 JS 侧约定一致,并让通知栏播放按钮走前台服务启动 */
  private fun pauseAfterEnded() {
    if (!player.playWhenReady) return
    // 不在 ExoPlayer 回调里直接调用播放器 API,避免重入
    mainHandler.post {
      if (released) return@post
      if (player.playbackState == Player.STATE_ENDED && player.playWhenReady) {
        player.pause()
      }
    }
  }

  fun release() {
    if (released) return
    released = true
    cancelPreload("Playback service was stopped")
    artworkExecutor.shutdownNow()
    player.removeListener(listener)
    player.release()
    mainHandler.removeCallbacksAndMessages(null)
    // 等预加载与封面下载退出后再释放缓存,避免并发访问
    preloadExecutor.execute {
      runCatching { artworkExecutor.awaitTermination(2, TimeUnit.SECONDS) }
      releaseCache()
    }
    preloadExecutor.shutdown()
  }

  private fun releaseCache() {
    val handle = cacheHandle() ?: return
    PlayerCache.release(handle)
  }

  private fun applyMetadataToItem() {
    val item = player.currentMediaItem
    if (item == null) {
      if (metadata != null) player.setMediaItem(buildItem(""))
      return
    }
    if (!hasResource && metadata == null) {
      player.clearMediaItems()
      return
    }
    val index = player.currentMediaItemIndex
    if (index == C.INDEX_UNSET) return
    player.replaceMediaItem(index, item.buildUpon().setMediaMetadata(buildMediaMetadata(metadata)).build())
  }

  /** http(s) 封面在后台加载,完成后以 artworkData 写入;本地路径仍只用 URI */
  private fun loadArtwork(url: String?) {
    if (url == artworkUrl) return
    artworkUrl = url
    // 切换封面时先清掉上一首的数据,避免新封面下载完成前继续显示旧封面
    artworkData = null
    if (url == null || !isHttpUrl(url)) return
    artworkExecutor.execute {
      val bytes = try {
        loadArtworkBytes(url)
      } catch (_: Exception) {
        null
      }
      mainHandler.post {
        if (released || artworkUrl != url) return@post
        if (bytes == null) {
          artworkUrl = null
          return@post
        }
        artworkData = bytes
        applyMetadataToItem()
      }
    }
  }

  /** 优先读取缓存中缩放后的封面;未命中则下载原图、缩放后写入缓存 */
  private fun loadArtworkBytes(url: String): ByteArray? {
    val activeCache = cache()
    val cacheKey = if (activeCache == null) null else ARTWORK_CACHE_KEY_PREFIX + url
    if (activeCache != null && cacheKey != null) readCachedArtwork(activeCache, cacheKey)?.let { return it }
    val original = downloadArtwork(url) ?: return null
    val bytes = shrinkArtwork(original) ?: return null
    if (activeCache != null && cacheKey != null) writeCachedArtwork(activeCache, cacheKey, bytes)
    return bytes
  }

  /** 读取缓存中已缩放的封面;内容损坏或已被淘汰时返回 null */
  private fun readCachedArtwork(activeCache: SimpleCache, cacheKey: String): ByteArray? {
    val span = try {
      activeCache.getCachedSpans(cacheKey).firstOrNull { it.isCached && it.position == 0L }
    } catch (_: Exception) {
      null
    } ?: return null
    val file = span.file ?: return null
    val length = span.length
    if (length <= 0L || length > MAX_ARTWORK_BYTES.toLong() || file.length() != length) return null
    val bytes = try {
      file.readBytes()
    } catch (_: Exception) {
      return null
    }
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
    if (bounds.outWidth <= 0 || bounds.outHeight <= 0) {
      // 缓存内容已损坏,删除后重新下载
      runCatching { activeCache.removeResource(cacheKey) }
      return null
    }
    return bytes
  }

  /** 将缩放后的封面写入 SimpleCache,失败不影响本次封面显示 */
  private fun writeCachedArtwork(activeCache: SimpleCache, cacheKey: String, bytes: ByteArray) {
    val length = bytes.size.toLong()
    if (length <= 0L) return
    val span = try {
      activeCache.startReadWriteNonBlocking(cacheKey, 0L, length)
    } catch (_: Exception) {
      null
    } ?: return
    if (!span.isHoleSpan()) return
    var file: File? = null
    var committed = false
    try {
      file = activeCache.startFile(cacheKey, 0L, length)
      FileOutputStream(file).use { it.write(bytes) }
      activeCache.commitFile(file, length)
      committed = true
    } catch (_: Exception) {
      // 写入缓存失败不影响本次封面显示
    } finally {
      if (!committed) file?.let { runCatching { it.delete() } }
      runCatching { activeCache.releaseHoleSpan(span) }
    }
  }

  private fun downloadArtwork(url: String): ByteArray? {
    val source = artworkHttpFactory.createDataSource()
    try {
      val length = source.open(DataSpec.Builder().setUri(url).build())
      if (length != C.LENGTH_UNSET.toLong() && length > MAX_ARTWORK_BYTES.toLong()) return null
      val out = ByteArrayOutputStream()
      val buffer = ByteArray(8192)
      var total = 0
      while (!released) {
        val read = source.read(buffer, 0, buffer.size)
        if (read < 0) break
        total += read
        if (total > MAX_ARTWORK_BYTES) return null
        out.write(buffer, 0, read)
      }
      if (released) return null
      return out.toByteArray()
    } finally {
      runCatching { source.close() }
    }
  }

  /** 最长边超过 MAX_ARTWORK_SIZE 时等比缩小,无法解码则返回 null */
  private fun shrinkArtwork(data: ByteArray): ByteArray? {
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeByteArray(data, 0, data.size, bounds)
    val longest = maxOf(bounds.outWidth, bounds.outHeight)
    if (longest <= 0) return null
    if (longest <= MAX_ARTWORK_SIZE) return data

    var sample = 1
    while (longest / (sample * 2) >= MAX_ARTWORK_SIZE) sample *= 2
    val decoded = BitmapFactory.decodeByteArray(
      data,
      0,
      data.size,
      BitmapFactory.Options().apply { inSampleSize = sample },
    ) ?: return null

    val scale = MAX_ARTWORK_SIZE.toFloat() / maxOf(decoded.width, decoded.height)
    val scaled = if (scale < 1f) {
      Bitmap.createScaledBitmap(
        decoded,
        (decoded.width * scale).toInt().coerceAtLeast(1),
        (decoded.height * scale).toInt().coerceAtLeast(1),
        true,
      )
    } else {
      decoded
    }
    val out = ByteArrayOutputStream()
    val format = if (scaled.hasAlpha()) Bitmap.CompressFormat.PNG else Bitmap.CompressFormat.JPEG
    val compressed = scaled.compress(format, 90, out)
    if (scaled !== decoded) scaled.recycle()
    decoded.recycle()
    return if (compressed && out.size() > 0) out.toByteArray() else null
  }

  private fun buildItem(url: String): MediaItem =
    MediaItem.Builder()
      .setUri(url)
      .setMediaId(buildMediaId(url))
      .setMediaMetadata(buildMediaMetadata(metadata))
      .build()

  private fun buildMediaId(url: String): String {
    if (refreshCount == 0) return url
    return if (url.isEmpty()) "metadata#$refreshCount" else "$url#$refreshCount"
  }

  private fun buildMediaMetadata(meta: PlayerMetadata?): MediaMetadata {
    val builder = MediaMetadata.Builder().setMediaType(MediaMetadata.MEDIA_TYPE_MUSIC)
    if (meta == null) return builder.build()
    builder.setTitle(meta.title).setArtist(meta.artist).setAlbumTitle(meta.album)
    meta.artwork?.takeIf { it.isNotBlank() }?.let { artwork ->
      if (isHttpUrl(artwork)) {
        artworkData?.let {
          builder.setArtworkData(it, MediaMetadata.PICTURE_TYPE_FRONT_COVER)
        }
      } else {
        builder.setArtworkUri(toUri(artwork))
      }
    }
    meta.duration?.let { builder.setDurationMs(it) }
    val extras = Bundle()
    meta.lyric?.let { extras.putString(KEY_LYRIC, it) }
    genreToken?.let { extras.putString(KEY_BLUETOOTH_GENRE, it) }
    if (!extras.isEmpty) builder.setExtras(extras)
    return builder.build()
  }

  private fun isHttpUrl(url: String?): Boolean =
    url != null && (url.startsWith("http://", true) || url.startsWith("https://", true))

  private fun toUri(value: String): Uri =
    if (value.startsWith("/")) Uri.fromFile(File(value)) else Uri.parse(value)

  private fun resolveState(): String {
    if (!hasResource) return PlayerStatus.NONE
    return when (player.playbackState) {
      Player.STATE_IDLE -> PlayerStatus.STOPPED
      Player.STATE_BUFFERING -> if (connecting) PlayerStatus.CONNECTING else PlayerStatus.BUFFERING
      Player.STATE_READY -> {
        connecting = false
        when {
          player.playWhenReady && player.playbackSuppressionReason == Player.PLAYBACK_SUPPRESSION_REASON_NONE -> {
            wasPlayed = true
            PlayerStatus.PLAYING
          }
          userPaused || wasPlayed -> PlayerStatus.PAUSED
          else -> PlayerStatus.READY
        }
      }
      Player.STATE_ENDED -> PlayerStatus.ENDED
      else -> PlayerStatus.NONE
    }
  }

  private fun refreshState() {
    val next = resolveState()
    if (next == lastState) return
    lastState = next
    emit(PlayerEventType.STATE, Bundle().apply { putString("state", next) })
  }

  /** 音频焦点丢失导致暂停时触发一次 */
  private fun markAudioFocusPaused() {
    if (player.playbackSuppressionReason == Player.PLAYBACK_SUPPRESSION_REASON_TRANSIENT_AUDIO_FOCUS_LOSS) {
      audioFocusPauseTransient = true
    }
    if (audioFocusPaused) return
    audioFocusPaused = true
    emit(
      PlayerEventType.AUDIO_FOCUS,
      Bundle().apply {
        putBoolean("paused", true)
        putBoolean("autoResume", audioFocusPauseTransient)
      },
    )
  }

  /** 音频焦点恢复且播放器自动继续播放时触发一次 */
  private fun checkAudioFocusResumed() {
    if (!audioFocusPaused) return
    if (!player.playWhenReady) return
    if (player.playbackSuppressionReason != Player.PLAYBACK_SUPPRESSION_REASON_NONE) return
    audioFocusPaused = false
    val transient = audioFocusPauseTransient
    audioFocusPauseTransient = false
    if (transient) {
      emit(
        PlayerEventType.AUDIO_FOCUS,
        Bundle().apply {
          putBoolean("paused", false)
          putBoolean("autoResume", false)
        },
      )
    }
  }

  private fun clearAudioFocusPause() {
    audioFocusPaused = false
    audioFocusPauseTransient = false
  }

  companion object {
    const val KEY_LYRIC = "lyric"
    private const val BYTES_PER_MB = 1024L * 1024L
    private const val ARTWORK_CACHE_KEY_PREFIX = "artwork:"

    // 蓝牙 AVRCP 会读取平台 MediaMetadata 的 GENRE 字段做变更判断,用不可见字符做刷新标记
    private const val KEY_BLUETOOTH_GENRE = "android.media.metadata.GENRE"
    private const val GENRE_TOKEN_A = "\u200B"
    private const val GENRE_TOKEN_B = "\u200B\u200B"
    private const val MAX_ARTWORK_BYTES = 30 * 1024 * 1024
    private const val MAX_ARTWORK_SIZE = 500
    private const val MAX_PRELOAD_BYTES = 1024L * 1024L
    private const val DEFAULT_MIN_BUFFER_MS = 50_000
    private const val MAX_BUFFER_MS = 10 * 60 * 1000
    private const val MAX_BUFFER_BYTES = 32 * 1024 * 1024
  }
}
