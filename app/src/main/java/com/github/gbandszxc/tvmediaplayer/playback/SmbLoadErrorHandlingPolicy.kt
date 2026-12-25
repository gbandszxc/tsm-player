package com.github.gbandszxc.tvmediaplayer.playback

import android.os.SystemClock
import androidx.annotation.VisibleForTesting
import androidx.media3.common.C
import androidx.media3.exoplayer.upstream.DefaultLoadErrorHandlingPolicy
import androidx.media3.exoplayer.upstream.LoadErrorHandlingPolicy
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.roundToLong
import kotlin.random.Random

/**
 * SMB 流加载重试策略：
 * - 仅对 [SmbRetryableErrorPolicy] 认定的瞬时网络/传输错误重试；
 * - 指数退避 1s -> 2s -> 4s -> 8s 封顶，叠加 ±20% 抖动，避免恢复瞬间请求风暴；
 * - 以「单次中断总恢复窗口」代替死板的重试次数：默认 180s。窗口内不再受 30s 空闲间隔启发式影响，
 *   只由显式 [resetWindow]（在播放器恢复稳定播放后调用）开启新一轮窗口；窗口耗尽后若故障仍持续，
 *   返回 [C.TIME_UNSET] 停止加载重试，交由 [SmbPlaybackRecoveryCoordinator] 兜底处理。
 * - 网络恢复（Wi-Fi/以太网链路重新可用）时，记录网络代次；正在退避中的重试若发现代次已变，
 *   跳过指数长等待（仅保留 [MIN_NETWORK_RECOVERY_DELAY_MS] 链路稳定保护间隔），实现事件加速。
 */
class SmbLoadErrorHandlingPolicy(
    private val elapsedRealtime: () -> Long = { SystemClock.elapsedRealtime() },
    private val networkGenerationProvider: () -> Long = { SmbNetworkRecoveryMonitor.generation.value },
    private val jitterRandom: Random = Random.Default,
    private val windowMs: Long = DEFAULT_RETRY_WINDOW_MS,
) : LoadErrorHandlingPolicy by DefaultLoadErrorHandlingPolicy(MIN_RETRY_COUNT_FOR_WINDOW) {

    private val stateByUri = ConcurrentHashMap<String, RetryWindow>()

    private data class RetryWindow(
        var firstFailureAtMs: Long,
        var lastFailureAtMs: Long,
        var lastNetworkGeneration: Long,
        var exhausted: Boolean = false,
    )

    override fun getMinimumLoadableRetryCount(dataType: Int): Int = MIN_RETRY_COUNT_FOR_WINDOW

    override fun getRetryDelayMsFor(loadErrorInfo: LoadErrorHandlingPolicy.LoadErrorInfo): Long {
        if (!SmbRetryableErrorPolicy.isRetryable(loadErrorInfo.exception)) {
            return C.TIME_UNSET
        }
        val key = retryKey(loadErrorInfo)
        val now = elapsedRealtime()
        val currentGeneration = networkGenerationProvider()

        val existing = stateByUri[key]
        if (existing == null) {
            stateByUri[key] = RetryWindow(now, now, currentGeneration)
            // 清理 10 分钟前的其它 URI 记录，避免长期播放歌单积累。
            stateByUri.entries.removeIf { now - it.value.lastFailureAtMs > CLEANUP_STALE_MS && it.key != key }
            return backoffDelayMs(loadErrorInfo.errorCount, jitterRandom)
        }

        // 如果上次失败发生在窗口之外很久（例如播放器已进入服务级兜底重连并最终恢复了一段时间），
        // 距离上次失败已超过整个恢复窗口，允许开启新窗口，避免跨多次断网永久锁死单曲。
        if (!existing.exhausted && now - existing.firstFailureAtMs >= windowMs) {
            existing.exhausted = true
        }
        if (existing.exhausted) {
            if (now - existing.lastFailureAtMs > windowMs) {
                existing.firstFailureAtMs = now
                existing.lastFailureAtMs = now
                existing.lastNetworkGeneration = currentGeneration
                existing.exhausted = false
                return backoffDelayMs(loadErrorInfo.errorCount, jitterRandom)
            }
            existing.lastFailureAtMs = now
            return C.TIME_UNSET
        }

        val networkJustRecovered = currentGeneration > existing.lastNetworkGeneration
        existing.lastNetworkGeneration = currentGeneration
        existing.lastFailureAtMs = now
        if (networkJustRecovered) {
            return MIN_NETWORK_RECOVERY_DELAY_MS
        }

        return backoffDelayMs(loadErrorInfo.errorCount, jitterRandom)
    }

    /** 播放器恢复稳定播放后调用，重置加载重试时间预算。 */
    fun resetWindow() {
        stateByUri.clear()
    }

    @VisibleForTesting
    internal fun trackedFailureCount(): Int = stateByUri.size

    private fun retryKey(loadErrorInfo: LoadErrorHandlingPolicy.LoadErrorInfo): String =
        loadErrorInfo.loadEventInfo.uri.toString()

    companion object {
        const val DEFAULT_RETRY_WINDOW_MS = 180_000L
        const val MIN_NETWORK_RECOVERY_DELAY_MS = 800L
        private const val CLEANUP_STALE_MS = 600_000L


        // 3 分钟窗口内按退避封顶 8s 计算最多约 20~25 次尝试，给足余量避免次数先耗尽。
        const val MIN_RETRY_COUNT_FOR_WINDOW = 40

        fun backoffDelayMs(errorCount: Int, random: Random = Random.Default): Long {
            val step = (errorCount - 1).coerceIn(0, 30)
            val baseMs = (1_000L shl step).coerceAtMost(8_000L)
            val jitterFactor = 0.8 + random.nextDouble() * 0.4
            return (baseMs * jitterFactor).roundToLong().coerceAtLeast(200L)
        }
    }
}
