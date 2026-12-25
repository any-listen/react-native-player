package com.player.service

import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.media.AudioManager
import android.os.Bundle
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
  private var bluetoothMonitor: BluetoothOutputMonitor? = null

  private val audioManager by lazy { getSystemService(Context.AUDIO_SERVICE) as AudioManager }

  override fun onCreate() {
    super.onCreate()
    val store = PlayerStore(this)
    val metadata = store.loadMetadata()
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
    if (metadata != null) createSession()
    bluetoothMonitor = BluetoothOutputMonitor(audioManager) {
      engine.refreshSessionMetadata()
    }.also { it.start() }
    PlayerHub.onServiceCreated(this)
  }

  override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
    // MediaButtonReceiver 使用 startForegroundService 启动,需在 5 秒内进入前台
    if (intent?.action == Intent.ACTION_MEDIA_BUTTON) {
      MediaButtonForegroundNotifier.enterForeground(this)
    }
    return super.onStartCommand(intent, flags, startId)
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

  private fun createSession() {
    val sessionPlayer = SessionPlayer(engine.player, ::dispatchPlayerAction)
    val builder = MediaSession.Builder(this, sessionPlayer)
      .setId(SESSION_ID)
      .setCallback(PlaybackSessionCallback())
    packageManager.getLaunchIntentForPackage(packageName)?.let {
      builder.setSessionActivity(
        PendingIntent.getActivity(this, 0, it, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT),
      )
    }
    val mediaSession = builder.build()
    session = mediaSession
    addSession(mediaSession)
  }

  fun updateMetadata(metadata: PlayerMetadata?) {
    if (metadata == null) {
      setShowNotificationForIdlePlayer(SHOW_NOTIFICATION_FOR_IDLE_PLAYER_NEVER)
      session?.let {
        removeSession(it)
        it.release()
      }
      session = null
      stopForeground(STOP_FOREGROUND_REMOVE)
      (getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager)
        .cancel(DefaultMediaNotificationProvider.DEFAULT_NOTIFICATION_ID)
      engine.updateMetadata(null)
    } else {
      setShowNotificationForIdlePlayer(SHOW_NOTIFICATION_FOR_IDLE_PLAYER_ALWAYS)
      engine.updateMetadata(metadata)
      if (session == null) createSession()
    }
  }

  override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaSession? {
    if (session == null) createSession()
    return session
  }

  override fun onDestroy() {
    bluetoothMonitor?.stop()
    bluetoothMonitor = null
    PlayerHub.onServiceDestroyed(this)
    session?.release()
    session = null
    engine.release()
    super.onDestroy()
  }

  private companion object {
    private const val SESSION_ID = "any_listen_player"
  }
}
