# @any-listen/react-native-player

React Native Android 原生播放器 TurboModule，基于 AndroidX Media3 (ExoPlayer) 实现。

- 播放队列与播放状态由 JS 侧管理，原生侧只负责单个资源的播放
- 支持媒体通知栏、蓝牙/媒体按键控制（通过 `playerAction` 事件回传给 JS）
- 支持后台播放、HTTP(S) 缓存与预加载
- 仅支持 Android 新架构 (TurboModule)

## 使用

需要在应用入口（如 `index.js`）引入本包，以注册接收原生事件的 Headless JS 任务：

```ts
import {
  addEventListener,
  startService,
  setOptions,
  setMediaSession,
  setResource,
  play,
} from '@any-listen/react-native-player'

addEventListener('playerState', ({ state }) => console.log('state', state))
addEventListener('playerError', ({ code, message }) => console.log(code, message))
addEventListener('playerAudioFocus', (e) => console.log(e))
addEventListener('playerAction', (action) => {
  // 处理通知栏、蓝牙与媒体按键操作
})

await setOptions({ maxCacheSize: 100, handleAudioFocus: true })
await startService()
await setMediaSession({
  title: 'Demo',
  artist: 'Artist',
  artwork: 'https://example.com/cover.jpg',
})
await setResource('https://example.com/song.mp3')
await play()
```

## 开发

```sh
yarn typecheck
yarn lint
yarn example android
```

## License

MIT
