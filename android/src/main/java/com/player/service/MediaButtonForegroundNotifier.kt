package com.player.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.pm.ServiceInfo
import android.os.Build
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.DefaultMediaNotificationProvider
import com.player.R
import com.player.core.PlayerStore

/** MediaButtonReceiver 通过 startForegroundService 启动服务,需要在 5 秒内切到前台 */
@UnstableApi
internal object MediaButtonForegroundNotifier {
  private const val CHANNEL_ID = "any_listen_player_media_button"
  private const val CHANNEL_NAME = "Playback"

  fun enterForeground(service: Service) {
    val manager = service.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
    // Android 13 以下的媒体通知按钮通过 ACTION_MEDIA_BUTTON 启动服务,每次点击都会走到这里。
    // 如果媒体通知已在通知栏,直接复用同一个通知调用 startForeground,
    // 否则占位通知会覆盖同 ID 的媒体通知,导致通知栏闪烁重建。
    val notification = manager.activeNotifications
      .firstOrNull { it.id == DefaultMediaNotificationProvider.DEFAULT_NOTIFICATION_ID }
      ?.notification
      ?: createPlaceholderNotification(service, manager)
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
      service.startForeground(
        DefaultMediaNotificationProvider.DEFAULT_NOTIFICATION_ID,
        notification,
        ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK,
      )
    } else {
      service.startForeground(DefaultMediaNotificationProvider.DEFAULT_NOTIFICATION_ID, notification)
    }
  }

  private fun createPlaceholderNotification(service: Service, manager: NotificationManager): Notification {
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O &&
      manager.getNotificationChannel(CHANNEL_ID) == null
    ) {
      manager.createNotificationChannel(
        NotificationChannel(CHANNEL_ID, CHANNEL_NAME, NotificationManager.IMPORTANCE_LOW),
      )
    }
    val title = PlayerStore(service).loadMetadata()?.title
      ?: service.applicationInfo.loadLabel(service.packageManager).toString()
    val builder = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
      Notification.Builder(service, CHANNEL_ID)
    } else {
      @Suppress("DEPRECATION")
      Notification.Builder(service)
    }
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
      builder.setForegroundServiceBehavior(Notification.FOREGROUND_SERVICE_IMMEDIATE)
    }
    service.packageManager.getLaunchIntentForPackage(service.packageName)?.let { launchIntent ->
      builder.setContentIntent(
        PendingIntent.getActivity(
          service,
          0,
          launchIntent,
          PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        ),
      )
    }
    return builder
      .setSmallIcon(R.drawable.logo)
      .setContentTitle(title)
      .setVisibility(Notification.VISIBILITY_PUBLIC)
      .setCategory(Notification.CATEGORY_TRANSPORT)
      .setOngoing(true)
      .build()
  }
}
