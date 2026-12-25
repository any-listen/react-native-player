package com.player.core

import android.content.Context
import org.json.JSONObject

data class PlayerOptions(
  /** MB,0 表示不启用缓存;仅在播放服务启动时生效 */
  val maxCacheSize: Long = 0L,
  /** 为 true 时,调用 setResource 后会将播放进度置为 0 并自动播放 */
  val autoPlay: Boolean = false,
  val handleAudioFocus: Boolean = true,
  val audioOffload: Boolean = false,
  val mute: Boolean = false,
  val volume: Float = 1f,
  val playbackRate: Float = 1f,
)

data class PlayerMetadata(
  val title: String,
  val artist: String? = null,
  val album: String? = null,
  val artwork: String? = null,
  val lyric: String? = null,
  val duration: Long? = null,
  val position: Long? = null,
) {
  // position 随播放持续变化,不参与一致性比较
  fun sameAs(other: PlayerMetadata?): Boolean = other != null && copy(position = null) == other.copy(position = null)
}

/** 原生层持久化,供播放服务启动时恢复 */
class PlayerStore(context: Context) {
  private val prefs = context.applicationContext.getSharedPreferences("any_listen_player", Context.MODE_PRIVATE)

  fun loadOptions(): PlayerOptions {
    val json = prefs.getString(KEY_OPTIONS, null)?.let { runCatching { JSONObject(it) }.getOrNull() }
      ?: JSONObject()
    val d = PlayerOptions()
    return PlayerOptions(
      maxCacheSize = json.optLong("maxCacheSize", d.maxCacheSize).coerceAtLeast(0L),
      autoPlay = json.optBoolean("autoPlay", d.autoPlay),
      handleAudioFocus = json.optBoolean("handleAudioFocus", d.handleAudioFocus),
      audioOffload = json.optBoolean("audioOffload", d.audioOffload),
      mute = json.optBoolean("mute", prefs.getBoolean(KEY_MUTE, d.mute)),
      volume = json.optDouble("volume", d.volume.toDouble()).toFloat().coerceIn(0f, 1f),
      playbackRate = json.optDouble("playbackRate", d.playbackRate.toDouble()).toFloat().coerceIn(0.1f, 4f),
    )
  }

  fun saveOptions(options: PlayerOptions) {
    val json = JSONObject()
      .put("maxCacheSize", options.maxCacheSize)
      .put("autoPlay", options.autoPlay)
      .put("handleAudioFocus", options.handleAudioFocus)
      .put("audioOffload", options.audioOffload)
      .put("mute", options.mute)
      .put("volume", options.volume.toDouble())
      .put("playbackRate", options.playbackRate.toDouble())
    prefs.edit().putString(KEY_OPTIONS, json.toString()).remove(KEY_MUTE).apply()
  }

  fun loadMetadata(): PlayerMetadata? {
    val json = prefs.getString(KEY_METADATA, null)?.let { runCatching { JSONObject(it) }.getOrNull() } ?: return null
    fun str(k: String) = if (json.has(k) && !json.isNull(k)) json.getString(k) else null
    fun long(k: String) = if (json.has(k) && !json.isNull(k)) json.getLong(k) else null
    return PlayerMetadata(
      title = str("title") ?: return null,
      artist = str("artist"),
      album = str("album"),
      artwork = str("artwork"),
      lyric = str("lyric"),
      duration = long("duration"),
      position = long("position"),
    )
  }

  fun saveMetadata(metadata: PlayerMetadata) {
    val json = JSONObject()
      .put("title", metadata.title)
      .put("artist", metadata.artist ?: JSONObject.NULL)
      .put("album", metadata.album ?: JSONObject.NULL)
      .put("artwork", metadata.artwork ?: JSONObject.NULL)
      .put("lyric", metadata.lyric ?: JSONObject.NULL)
      .put("duration", metadata.duration ?: JSONObject.NULL)
      .put("position", metadata.position ?: JSONObject.NULL)
    prefs.edit().putString(KEY_METADATA, json.toString()).apply()
  }

  fun clearMetadata() {
    prefs.edit().remove(KEY_METADATA).apply()
  }

  private companion object {
    const val KEY_OPTIONS = "options"
    const val KEY_METADATA = "metadata"
    const val KEY_MUTE = "mute"
  }
}
