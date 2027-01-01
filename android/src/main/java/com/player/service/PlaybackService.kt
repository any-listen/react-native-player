package com.player.service

import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.media.AudioManager
import android.os.Build
import android.os.Bundle
import android.util.Log
import android.view.KeyEvent
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.DefaultMediaNotificationProvider
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSessionService
import com.player.core.AudioEngine
import com.player.core.PlayerAction
import com.player.core.PlayerEventType
import com.player.core.PlayerMetadata
import com.player.core.PlayerStore
import com.player.core.SessionPlayer

@UnstableApi
class PlaybackService : MediaSessionService() {
  lateinit var engine: AudioEngine
    private set
  private var session: MediaSession? = null
  private var currentMetadata: PlayerMetadata? = null
  private var bluetoothMonitor: BluetoothOutputMonitor? = null

  private val audioManager by lazy { getSystemService(Context.AUDIO_SERVICE) as AudioManager }

  override fun onCreate() {
    super.onCreate()
    val store = PlayerStore(this)
    val metadata = store.loadMetadata()
    currentMetadata = metadata
    engine = AudioEngine(this, store.loadOptions(), metadata) { event, data ->
      PlayerEventService.dispatch(this, event, data)
    }

    setMediaNotificationProvider(PlayerNotificationProvider(this))
    setShowNotificationForIdlePlayer(
      if (metadata != null) {
        SHOW_NOTIFICATION_FOR_IDLE_PLAYER_ALWAYS
      } else {
        SHOW_NOTIFICATION_FOR_IDLE_PLAYER_NEVER
      }
    )
    if (metadata != null) addSession(createSession())
    bluetoothMonitor = BluetoothOutputMonitor(audioManager) {
      engine.refreshSessionMetadata()
    }.also { it.start() }
    PlayerHub.onServiceCreated(this)
  }

  override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
    if (intent?.action == Intent.ACTION_MEDIA_BUTTON && needsForeground(intent)) {
      try {
        MediaButtonForegroundNotifier.enterForeground(this)
      } catch (e: Exception) {
        Log.w(TAG, "enterForeground failed", e)
      }
    }
    return super.onStartCommand(intent, flags, startId)
  }

  /** 判断这次 ACTION_MEDIA_BUTTON 是否通过 startForegroundService 启动,需要在 5 秒内进入前台 */
  private fun needsForeground(intent: Intent): Boolean {
    val event = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
      intent.getParcelableExtra(Intent.EXTRA_KEY_EVENT, KeyEvent::class.java)
    } else {
      @Suppress("DEPRECATION")
      intent.getParcelableExtra(Intent.EXTRA_KEY_EVENT)
    } ?: return false
    // MediaButtonReceiver 转发的 Intent 不带 session data;API 26+ 只会转发播放键,始终通过 startForegroundService 启动
    if (intent.data == null) {
      return when (event.keyCode) {
        KeyEvent.KEYCODE_MEDIA_PLAY,
        KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE,
        KeyEvent.KEYCODE_HEADSETHOOK -> true
        else -> false
      }
    }
    // 带 session data 的 Intent 来自通知栏/PlaybackPendingIntent:Media3 在未请求播放时对全部按钮都使用 getForegroundService
    return !engine.player.playWhenReady
  }

  private fun dispatchPlayerAction(action: String, value: Long?) {
    val data = Bundle().apply {
      putString("action", action)
      if (value != null) {
        when (action) {
          PlayerAction.SEEK -> putDouble("position", value.toDouble())
          PlayerAction.SEEK_BACK, PlayerAction.SEEK_FORWARD -> putDouble("increment", value.toDouble())
        }
      }
    }
    PlayerEventService.dispatch(this, PlayerEventType.ACTION, data)
  }

  private fun createSession(): MediaSession {
    val sessionPlayer = SessionPlayer(engine.player, ::dispatchPlayerAction)
    val builder = MediaSession.Builder(this, sessionPlayer)
      .setId(SESSION_ID)
      .setCallback(PlaybackSessionCallback(::dispatchPlayerAction))
    packageManager.getLaunchIntentForPackage(packageName)?.let {
      builder.setSessionActivity(
        PendingIntent.getActivity(this, 0, it, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT),
      )
    }
    val mediaSession = builder.build()
    mediaSession.setMediaButtonPreferences(
      listOf(
        PlayerNotificationProvider.createPlaceholderButton(),
        PlayerNotificationProvider.createExitButton(),
      ),
    )
    session = mediaSession
    return mediaSession
  }

  fun updateMetadata(metadata: PlayerMetadata?) {
    if (metadata == currentMetadata) {
      if (metadata != null && session == null) addSession(createSession())
      return
    }
    currentMetadata = metadata
    if (metadata == null) {
      setShowNotificationForIdlePlayer(SHOW_NOTIFICATION_FOR_IDLE_PLAYER_NEVER)
      session?.let {
        removeSession(it)
        it.release()
      }
      session = null
      engine.updateMetadata(null)
    } else {
      setShowNotificationForIdlePlayer(SHOW_NOTIFICATION_FOR_IDLE_PLAYER_ALWAYS)
      engine.updateMetadata(metadata)
      if (session == null) addSession(createSession())
    }
  }

  override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaSession? {
    if (session == null) {
      // 媒体键冷启动时即使没有持久化的 metadata 也要给出 session,
      // 否则 Media3 会直接停掉服务,按键事件送不到 JS,无法恢复播放
      if (currentMetadata == null && !isMediaButtonStart(controllerInfo)) return null
      // onGetSession 返回的 session 由 Media3 自动 addSession
      createSession()
    }
    return session
  }

  /**
   * 媒体键经 MediaButtonReceiver 启动服务(App 未运行,或已退出清掉了 metadata)时,
   * Media3 会用带 [MediaSessionService.CONNECTION_HINT_KEY_CONTROLLER_INFO_TYPE] hint 的
   * fallback controller 调用 onGetSession;按键随后经 onMediaButtonEvent 转成 playerAction 交给 JS
   */
  private fun isMediaButtonStart(controllerInfo: MediaSession.ControllerInfo): Boolean =
    controllerInfo.connectionHints.getString(
      MediaSessionService.CONNECTION_HINT_KEY_CONTROLLER_INFO_TYPE,
    ) == Intent.ACTION_MEDIA_BUTTON

  /**
   * 主动移除通知栏的媒体通知/占位通知。Media3 的 onDestroy 不会处理通知,
   * 服务停止后通知会残留到进程被结束,表现为通知栏突兀消失,
   * 所以停止/销毁服务前需要先同步清理通知(不影响 MediaButtonReceiver 的媒体键注册)
   */
  fun clearNotification() {
    stopForeground(STOP_FOREGROUND_REMOVE)
    (getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager).cancel(
      DefaultMediaNotificationProvider.DEFAULT_NOTIFICATION_ID,
    )
  }

  override fun onDestroy() {
    bluetoothMonitor?.stop()
    bluetoothMonitor = null
    PlayerHub.onServiceDestroyed(this)
    session?.release()
    session = null
    engine.release()
    super.onDestroy()
    // 释放 session 后 Media3 不会再更新通知,此时再清理一遍,避免暂停时的异步通知更新重新弹出
    clearNotification()
    // onDestroy 执行完才算彻底停止,通知等待的调用方(JS stopService)
    PlayerHub.onServiceStopped()
  }

  private companion object {
    private const val SESSION_ID = "any_listen_player"
    private const val TAG = "PlaybackService"
  }
}
