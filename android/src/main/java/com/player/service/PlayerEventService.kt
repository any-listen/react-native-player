package com.player.service

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.util.Log
import com.facebook.react.HeadlessJsTaskService
import com.facebook.react.bridge.Arguments
import com.facebook.react.jstasks.HeadlessJsTaskConfig

/** 把原生播放器事件通过 HeadlessJS 任务送到 JS;应用未启动时也会拉起 JS 运行时 */
class PlayerEventService : HeadlessJsTaskService() {
  override fun getTaskConfig(intent: Intent?): HeadlessJsTaskConfig? {
    val extras = intent?.extras ?: return null
    return HeadlessJsTaskConfig(TASK_KEY, Arguments.fromBundle(extras), 0, true)
  }

  companion object {
    const val TASK_KEY = "AnyListenPlayerEvent"
    private const val TAG = "PlayerEventService"

    fun dispatch(context: Context, event: String, data: Bundle) {
      val intent = Intent(context, PlayerEventService::class.java).putExtras(data).putExtra("event", event)
      try {
        context.startService(intent)
      } catch (e: Exception) {
        Log.w(TAG, "dispatch $event failed", e)
      }
    }
  }
}
