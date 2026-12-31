package com.player.core

object PlayerStatus {
  const val NONE = "none"
  const val READY = "ready"
  const val STOPPED = "stopped"
  const val PAUSED = "paused"
  const val PLAYING = "playing"
  const val CONNECTING = "connecting"
  const val BUFFERING = "buffering"
  const val ENDED = "ended"
}

object PlayerAction {
  const val PLAY = "play"
  const val PAUSE = "pause"
  const val NEXT = "next"
  const val PREVIOUS = "previous"
  const val STOP = "stop"
  const val EXIT = "exit"
  const val SEEK = "seek"
  const val SEEK_BACK = "seekBack"
  const val SEEK_FORWARD = "seekForward"
}

object PlayerEventType {
  const val ACTION = "playerAction"
  const val ERROR = "playerError"
  const val STATE = "playerState"
  const val AUDIO_FOCUS = "playerAudioFocus"
}
