export type PlayerState =
  | 'none'
  | 'ready'
  | 'stopped'
  | 'paused'
  | 'playing'
  | 'connecting'
  | 'buffering'
  | 'ended'

export type PlayerActionEvent =
  | { action: 'play' }
  | { action: 'pause' }
  | { action: 'next' }
  | { action: 'previous' }
  | { action: 'stop' }
  | { action: 'exit' }
  | { action: 'seek'; position: number }
  | { action: 'seekBack'; increment?: number }
  | { action: 'seekForward'; increment?: number }

export interface PlayerEventMap {
  playerAction: PlayerActionEvent
  playerError: { code: string; message: string }
  playerState: { state: PlayerState }
  /** 音频焦点丢失导致暂停 / 恢复焦点后自动继续播放 */
  playerAudioFocus: {
    /** 当前是否因丢失音频焦点而暂停 */
    paused: boolean
    /** 是否可能在重新获得音频焦点后自动恢复播放(仅暂停时为 true 有意义) */
    autoResume: boolean
  }
}

type Listener<K extends keyof PlayerEventMap> = (
  payload: PlayerEventMap[K]
) => void

export type PlayerEventData = { event: string; [key: string]: unknown }

const listeners: { [K in keyof PlayerEventMap]: Set<Listener<K>> } = {
  playerAction: new Set(),
  playerError: new Set(),
  playerState: new Set(),
  playerAudioFocus: new Set(),
}

interface PendingPlayerAction {
  action: PlayerActionEvent
  at: number
}

// 冷启动时 Headless JS 可能早于业务监听注册完成,暂存播放动作待监听注册后再补发
const pendingPlayerActions: PendingPlayerAction[] = []
const MAX_PENDING_PLAYER_ACTIONS = 16
// 超过该时间的暂存动作视为过期丢弃,避免 UI 初始化后重放迟到的旧操作
const PLAYER_ACTION_MAX_AGE_MS = 10_000

const prunePendingPlayerActions = (now: number) => {
  while (pendingPlayerActions.length > 0) {
    const first = pendingPlayerActions[0]
    if (!first || now - first.at <= PLAYER_ACTION_MAX_AGE_MS) break
    pendingPlayerActions.shift()
  }
}

const queuePlayerAction = (action: PlayerActionEvent) => {
  const now = Date.now()
  prunePendingPlayerActions(now)
  pendingPlayerActions.push({ action, at: now })
  if (pendingPlayerActions.length > MAX_PENDING_PLAYER_ACTIONS) {
    pendingPlayerActions.splice(
      0,
      pendingPlayerActions.length - MAX_PENDING_PLAYER_ACTIONS
    )
  }
}

export const dispatchPlayerEvent = (data: PlayerEventData) => {
  const event = data.event
  const set = listeners[event as keyof PlayerEventMap] as
    Set<(payload: unknown) => void> | undefined
  if (!set) return

  // event 字段只用于路由,不包含在事件负载里
  const payload: Record<string, unknown> = { ...data }
  delete payload.event

  if (set.size > 0) {
    set.forEach((listener) => {
      listener(payload)
    })
    return
  }
  if (event === 'playerAction') {
    queuePlayerAction(payload as unknown as PlayerActionEvent)
  }
}

export const addEventListener = <K extends keyof PlayerEventMap>(
  event: K,
  listener: Listener<K>
) => {
  listeners[event].add(listener)
  if (event === 'playerAction' && pendingPlayerActions.length > 0) {
    prunePendingPlayerActions(Date.now())
    const actions = pendingPlayerActions.splice(0)
    const actionListener = listener as Listener<'playerAction'>
    actions.forEach(({ action }) => {
      actionListener(action)
    })
  }
  return () => {
    listeners[event].delete(listener)
  }
}
