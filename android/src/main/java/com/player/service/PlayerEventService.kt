package com.player.service

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.util.Log
import com.facebook.react.HeadlessJsTaskService
import com.facebook.react.ReactApplication
import com.facebook.react.bridge.Arguments
import com.facebook.react.bridge.ReactContext
import com.facebook.react.bridge.UiThreadUtil
import com.facebook.react.internal.featureflags.ReactNativeNewArchitectureFeatureFlags
import com.facebook.react.jstasks.HeadlessJsTaskConfig
import com.facebook.react.jstasks.HeadlessJsTaskContext

/** 把原生播放器事件通过 HeadlessJS 任务送到 JS;应用未启动时也会拉起 JS 运行时 */
class PlayerEventService : HeadlessJsTaskService() {
  override fun getTaskConfig(intent: Intent?): HeadlessJsTaskConfig? {
    val extras = intent?.extras ?: return null
    return HeadlessJsTaskConfig(TASK_KEY, Arguments.fromBundle(extras), 0, true)
  }

  // 事件只应投递一次,避免进程被回收后系统重新投递最后一次播放动作
  override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
    super.onStartCommand(intent, flags, startId)
    return START_NOT_STICKY
  }

  companion object {
    const val TASK_KEY = "AnyListenPlayerEvent"
    private const val TAG = "PlayerEventService"

    fun dispatch(context: Context, event: String, data: Bundle) {
      val extras = Bundle(data).apply { putString("event", event) }
      val reactContext = currentReactContext(context)
      if (reactContext != null) {
        // JS 运行时已存在时直接调用 HeadlessJS 任务,不经过 Service 启动,
        // 避免应用在后台/服务不在前台时 startService 被系统限制导致事件丢失
        UiThreadUtil.runOnUiThread {
          try {
            val config = HeadlessJsTaskConfig(TASK_KEY, Arguments.fromBundle(extras), 0, true)
            HeadlessJsTaskContext.getInstance(reactContext).startTask(config)
          } catch (e: Exception) {
            Log.w(TAG, "dispatch $event failed", e)
          }
        }
        return
      }
      // JS 运行时尚未初始化(例如进程被媒体键/通知栏冷启动),通过 HeadlessJsTaskService 拉起 JS
      try {
        context.startService(Intent(context, PlayerEventService::class.java).putExtras(extras))
      } catch (e: Exception) {
        Log.w(TAG, "dispatch $event failed", e)
      }
    }

    private fun currentReactContext(context: Context): ReactContext? {
      val app = context.applicationContext as? ReactApplication ?: return null
      return try {
        if (ReactNativeNewArchitectureFeatureFlags.enableBridgelessArchitecture()) {
          app.reactHost?.currentReactContext
        } else {
          @Suppress("DEPRECATION")
          app.reactNativeHost.reactInstanceManager.currentReactContext
        }
      } catch (e: Exception) {
        Log.w(TAG, "get react context failed", e)
        null
      }
    }
  }
}
