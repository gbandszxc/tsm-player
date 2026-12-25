package com.github.gbandszxc.tvmediaplayer.playback

import android.os.SystemClock
import androidx.media3.common.PlaybackException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.selects.select
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull

/**
 * 服务级 SMB 播放断线重连协调器（P0 兜底，处理 Media3 加载重试耗尽进入 STATE_IDLE 后的场景）。
 *
 * 特性：
 * - 仅对可重试的瞬时网络 IO 错误启动；文件不存在/密码错误直接忽略；
 * - 只在 playWhenReady=true（用户希望播放）时恢复；用户手动暂停、切歌、睡眠定时立即停止重连；
 * - 指数退避 2s -> 5s -> 10s -> 20s -> 30s 封顶，并受总时间预算 [maxWindowMs]（默认 3 分钟）约束；
 * - 退避期间若收到网络恢复信号，立即提前执行重试，不干等长退避；
 * - 重连过程中播放器一旦自行进入 STATE_READY（例如 Media3 内部重试成功），立即判定恢复成功。
 */
class SmbPlaybackRecoveryCoordinator(
    private val scope: CoroutineScope,
    private val callbacks: Callbacks,
    private val nowMs: () -> Long = { SystemClock.elapsedRealtime() },
    private val delaysMs: LongArray = DEFAULT_BACKOFF_DELAYS_MS,
    private val maxWindowMs: Long = DEFAULT_MAX_WINDOW_MS,
    private val attemptTimeoutMs: Long = DEFAULT_ATTEMPT_TIMEOUT_MS,
) {
    interface Callbacks {
        /** 返回当前播放目标；如果当前没有可恢复的曲目返回 null。 */
        fun currentPlayback(): PlaybackSnapshot?

        /** 对当前播放器执行断点重连（seekTo 当前位置 + prepare + play）。 */
        fun performReconnect(snapshot: PlaybackSnapshot)

        /** 预算耗尽后明确停止播放意图，使播放按钮与无声状态一致。 */
        fun onGaveUp()
    }

    data class PlaybackSnapshot(
        val mediaKey: String,
        val index: Int,
        val positionMs: Long,
        val playWhenReady: Boolean,
    )

    private class PendingAttempt(
        val mediaKey: String,
        val result: CompletableDeferred<AttemptOutcome>,
    )

    internal enum class AttemptOutcome { RECOVERED, RETRY_LATER, FATAL }

    private sealed interface WaitSignal {
        data class Completed(val outcome: AttemptOutcome) : WaitSignal
        data object NetworkRecovered : WaitSignal
    }

    private val networkRecoverySignals = MutableSharedFlow<Unit>(
        replay = 0,
        extraBufferCapacity = 1,
    )

    private var recoveryJob: Job? = null
    private var networkSignalJob: Job? = null
    @Volatile private var pendingAttempt: PendingAttempt? = null

    val isRecovering: Boolean get() = recoveryJob?.isActive == true

    init {
        networkSignalJob = scope.launch {
            // 外部网络回调通过 [notifyNetworkRecovered] 汇入 MutableSharedFlow
            networkRecoverySignals
                .collect { notifyNetworkSignalInternal() }
        }
    }

    /** 外部（ConnectivityManager.NetworkCallback）通知网络恢复。 */
    fun notifyNetworkRecovered() {
        networkRecoverySignals.tryEmit(Unit)
    }

    @Volatile private var activeNetworkSignal: CompletableDeferred<Unit>? = null

    private fun notifyNetworkSignalInternal() {
        activeNetworkSignal?.complete(Unit)
    }

    fun onPlayerError(error: PlaybackException) {
        val retryable = SmbRetryableErrorPolicy.isRetryablePlaybackError(error)
        val pending = pendingAttempt
        if (pending != null) {
            if (!retryable) {
                pending.result.complete(AttemptOutcome.FATAL)
            } else {
                pending.result.complete(AttemptOutcome.RETRY_LATER)
                return
            }
        }

        if (!retryable) return
        val snapshot = callbacks.currentPlayback() ?: return
        if (!snapshot.playWhenReady) return

        if (recoveryJob?.isActive == true) {
            return
        }
        startRecovery(snapshot.mediaKey)
    }

    /** 播放器进入 STATE_READY 且仍在尝试自动播放时回调，用于立即确认恢复成功。 */
    fun onPlaybackReady() {
        pendingAttempt?.result?.complete(AttemptOutcome.RECOVERED)
    }

    fun onUserPaused() {
        cancelRecovery(resetStatus = true)
    }

    fun onMediaItemTransition() {
        cancelRecovery(resetStatus = true)
    }

    fun dispose() {
        cancelRecovery(resetStatus = true)
        networkSignalJob?.cancel()
        networkSignalJob = null
    }

    private fun startRecovery(mediaKey: String) {
        recoveryJob?.cancel()
        recoveryJob = scope.launch {
            val startedAt = nowMs()
            var attemptIndex = 0

            loop@ while (currentCoroutineContext().isActive) {
                val elapsed = nowMs() - startedAt
                if (elapsed >= maxWindowMs) break

                val snapshot = callbacks.currentPlayback()
                if (snapshot == null || snapshot.mediaKey != mediaKey || !snapshot.playWhenReady) {
                    cancelRecovery(resetStatus = true)
                    return@launch
                }

                val backoffMs = (delaysMs.getOrElse(attemptIndex) { delaysMs.last() })
                    .coerceAtMost((maxWindowMs - elapsed).coerceAtLeast(0L))
                attemptIndex++
                SmbPlaybackRecoveryStatus.update(SmbPlaybackRecoveryState.Reconnecting(mediaKey, attemptIndex))

                val deferred = CompletableDeferred<AttemptOutcome>()
                val networkSignal = CompletableDeferred<Unit>()
                pendingAttempt = PendingAttempt(mediaKey, deferred)
                activeNetworkSignal = networkSignal
                val outcome: AttemptOutcome
                try {
                    // 1. 退避等待：可被网络恢复信号或外部事件提前结束
                    val backoffResult = withTimeoutOrNull(backoffMs) {
                        select<WaitSignal> {
                            deferred.onAwait { value -> WaitSignal.Completed(value) }
                            networkSignal.onAwait { WaitSignal.NetworkRecovered }
                        }
                    }
                    val signalToOutcome = when (backoffResult) {
                        is WaitSignal.Completed -> backoffResult.outcome
                        is WaitSignal.NetworkRecovered -> null // 立即发起一次重连
                        null -> null // 正常退避到期，发起重连
                    }

                    if (signalToOutcome != null) {
                        outcome = signalToOutcome
                    } else {
                        // 2. 检查预算与播放意图后发起一次重连
                        val nowSnapshot = callbacks.currentPlayback()
                        val stillValid = nowSnapshot != null &&
                            nowSnapshot.mediaKey == mediaKey &&
                            nowSnapshot.playWhenReady &&
                            nowMs() - startedAt < maxWindowMs
                        if (!stillValid) {
                            outcome = AttemptOutcome.FATAL
                        } else {
                            callbacks.performReconnect(nowSnapshot!!)
                            outcome = try {
                                withTimeout(attemptTimeoutMs) { deferred.await() }
                            } catch (_: TimeoutCancellationException) {
                                AttemptOutcome.RETRY_LATER
                            }
                        }
                    }
                } finally {
                    if (pendingAttempt?.result === deferred) {
                        pendingAttempt = null
                    }
                    if (activeNetworkSignal === networkSignal) {
                        activeNetworkSignal = null
                    }
                }

                when (outcome) {
                    AttemptOutcome.RECOVERED -> {
                        SmbPlaybackRecoveryStatus.update(
                            SmbPlaybackRecoveryState.Recovered(mediaKey, nowMs())
                        )
                        return@launch
                    }
                    AttemptOutcome.FATAL -> {
                        SmbPlaybackRecoveryStatus.update(SmbPlaybackRecoveryState.Idle)
                        return@launch
                    }
                    AttemptOutcome.RETRY_LATER -> continue@loop
                }
            }

            val current = callbacks.currentPlayback()
            if (!currentCoroutineContext().isActive || current == null || current.mediaKey != mediaKey) {
                SmbPlaybackRecoveryStatus.update(SmbPlaybackRecoveryState.Idle)
            } else {
                SmbPlaybackRecoveryStatus.update(SmbPlaybackRecoveryState.GaveUp(mediaKey, nowMs()))
                callbacks.onGaveUp()
            }
        }
    }

    private fun cancelRecovery(resetStatus: Boolean) {
        pendingAttempt = null
        activeNetworkSignal = null
        recoveryJob?.cancel()
        recoveryJob = null
        if (resetStatus) {
            SmbPlaybackRecoveryStatus.update(SmbPlaybackRecoveryState.Idle)
        }
    }

    companion object {
        val DEFAULT_BACKOFF_DELAYS_MS = longArrayOf(2_000L, 5_000L, 10_000L, 20_000L, 30_000L)
        const val DEFAULT_MAX_WINDOW_MS = 180_000L
        const val DEFAULT_ATTEMPT_TIMEOUT_MS = 45_000L
    }
}
