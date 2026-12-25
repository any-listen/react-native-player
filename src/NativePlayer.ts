import { TurboModuleRegistry, type TurboModule } from 'react-native'

export interface Options {
  /** 最大缓存大小(MB),0 表示不缓存;仅在播放服务启动时生效 */
  maxCacheSize?: number
  /** 为 true 时,调用 setResource 后会将播放进度置为 0 并自动播放 */
  autoPlay?: boolean
  handleAudioFocus?: boolean
  audioOffload?: boolean
  mute?: boolean
  volume?: number
  playbackRate?: number
}

export interface Metadata {
  title: string
  artist?: string
  album?: string
  artwork?: string
  lyric?: string
  duration?: number
  position?: number
}

export interface Times {
  duration: number
  buffered: number
  position: number
}

export interface Spec extends TurboModule {
  startService(): Promise<void>
  stopService(): Promise<void>

  setOptions(opts: Options): Promise<void>
  setMediaSession(metadata: Metadata | null): Promise<void>

  setResource(url: string): Promise<void>
  preload(url: string): Promise<void>
  play(): Promise<void>
  pause(): Promise<void>
  stop(): Promise<void>
  getTimes(): Promise<Times>
  getState(): Promise<string>
  setCurrentTime(timeMs: number): Promise<void>
  setVolume(volume: number): Promise<void>
  setMute(mute: boolean): Promise<void>
  setPlaybackRate(rate: number): Promise<void>
}

export default TurboModuleRegistry.getEnforcing<Spec>('Player')
