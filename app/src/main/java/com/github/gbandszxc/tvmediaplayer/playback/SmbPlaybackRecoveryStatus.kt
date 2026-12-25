package com.github.gbandszxc.tvmediaplayer.playback

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * 服务侧 SMB 播放自动恢复状态，用于驱动播放页右上角轻提示与播放按钮状态。
 */
sealed interface SmbPlaybackRecoveryState {
    data object Idle : SmbPlaybackRecoveryState
    data class Reconnecting(val mediaKey: String, val attempt: Int) : SmbPlaybackRecoveryState
    data class Recovered(val mediaKey: String, val atElapsedMs: Long) : SmbPlaybackRecoveryState
    data class GaveUp(val mediaKey: String, val atElapsedMs: Long) : SmbPlaybackRecoveryState

    val isReconnecting: Boolean get() = this is Reconnecting

    fun sameMedia(mediaKey: String): Boolean = when (this) {
        is Reconnecting -> this.mediaKey == mediaKey
        is Recovered -> this.mediaKey == mediaKey
        is GaveUp -> this.mediaKey == mediaKey
        Idle -> false
    }
}

object SmbPlaybackRecoveryStatus {
    private val _state = MutableStateFlow<SmbPlaybackRecoveryState>(SmbPlaybackRecoveryState.Idle)
    val state: StateFlow<SmbPlaybackRecoveryState> = _state.asStateFlow()

    fun update(next: SmbPlaybackRecoveryState) {
        _state.value = next
    }

    fun reset() {
        _state.value = SmbPlaybackRecoveryState.Idle
    }
}
