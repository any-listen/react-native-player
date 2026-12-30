import { AppRegistry } from 'react-native'

import {
  dispatchPlayerEvent,
  type PlayerEventData,
  type PlayerState,
} from './events'
import NativePlayer, {
  type Metadata,
  type Options,
  type Times,
} from './NativePlayer'

export { addEventListener } from './events'
export type { PlayerActionEvent, PlayerEventMap, PlayerState } from './events'
export type { Metadata, Options, Times }

// 必须在应用入口 import 本模块,这样 APP 未启动时由原生服务拉起 JS 也能收到事件
AppRegistry.registerHeadlessTask(
  'AnyListenPlayerEvent',
  () => async (data: PlayerEventData) => {
    try {
      dispatchPlayerEvent(data)
    } catch (err) {
      // 监听器抛错时也要让 headless task 正常结束,避免原生侧任务状态无法清理
      console.error('dispatch player event failed', err)
    }
  }
)

export const startService = async () => {
  await NativePlayer.startService()
}
export const stopService = async () => {
  await NativePlayer.stopService()
}

export const setOptions = async (opts: Options) => {
  await NativePlayer.setOptions(opts)
}
export const setMediaSession = async (metadata: Metadata | null) => {
  await NativePlayer.setMediaSession(metadata)
}

export const setResource = async (url: string) => {
  await NativePlayer.setResource(url)
}
export const preload = async (url: string) => {
  await NativePlayer.preload(url)
}
export const play = async () => {
  await NativePlayer.play()
}
export const pause = async () => {
  await NativePlayer.pause()
}
export const stop = async () => {
  await NativePlayer.stop()
}
export const getTimes = async (): Promise<Times> => NativePlayer.getTimes()
export const getState = async () =>
  (await NativePlayer.getState()) as PlayerState
export const setCurrentTime = async (timeMs: number) => {
  await NativePlayer.setCurrentTime(timeMs)
}
export const setVolume = async (volume: number) => {
  await NativePlayer.setVolume(volume)
}
export const setMute = async (mute: boolean) => {
  await NativePlayer.setMute(mute)
}
export const setPlaybackRate = async (rate: number) => {
  await NativePlayer.setPlaybackRate(rate)
}
