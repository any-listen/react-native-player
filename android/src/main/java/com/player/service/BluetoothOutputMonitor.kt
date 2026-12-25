package com.player.service

import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.os.Build
import android.os.Handler
import android.os.Looper

/** 监听蓝牙输出设备变化,在设备连接后触发媒体元数据刷新 */
internal class BluetoothOutputMonitor(
  private val audioManager: AudioManager,
  private val onBluetoothConnected: () -> Unit,
) {
  private val handler = Handler(Looper.getMainLooper())
  private val bluetoothOutputs = mutableSetOf<Int>()
  private val refreshRunnable = Runnable { onBluetoothConnected() }

  private val audioDeviceCallback = object : AudioDeviceCallback() {
    override fun onAudioDevicesAdded(addedDevices: Array<out AudioDeviceInfo>) {
      var bluetoothAdded = false
      for (device in addedDevices) {
        if (!device.isBluetoothOutput()) continue
        if (bluetoothOutputs.add(device.id)) bluetoothAdded = true
      }
      if (bluetoothAdded) scheduleRefresh()
    }

    override fun onAudioDevicesRemoved(removedDevices: Array<out AudioDeviceInfo>) {
      for (device in removedDevices) bluetoothOutputs.remove(device.id)
    }
  }

  fun start() {
    audioManager.getDevices(AudioManager.GET_DEVICES_OUTPUTS)
      .filter { it.isBluetoothOutput() }
      .forEach { bluetoothOutputs.add(it.id) }
    audioManager.registerAudioDeviceCallback(audioDeviceCallback, handler)
  }

  fun stop() {
    audioManager.unregisterAudioDeviceCallback(audioDeviceCallback)
    handler.removeCallbacksAndMessages(null)
  }

  private fun scheduleRefresh() {
    // A2DP 建立后 AVRCP 可能稍晚才连接,间隔刷新几次确保系统蓝牙栈在连接后收到元数据变更
    for (delay in REFRESH_DELAYS_MS) {
      handler.postDelayed(refreshRunnable, delay)
    }
  }

  private fun AudioDeviceInfo.isBluetoothOutput(): Boolean {
    if (type == AudioDeviceInfo.TYPE_BLUETOOTH_A2DP || type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO) return true
    return Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
      (type == AudioDeviceInfo.TYPE_BLE_HEADSET || type == AudioDeviceInfo.TYPE_BLE_SPEAKER)
  }

  private companion object {
    private val REFRESH_DELAYS_MS = longArrayOf(0L, 1_000L, 2_500L)
  }
}
