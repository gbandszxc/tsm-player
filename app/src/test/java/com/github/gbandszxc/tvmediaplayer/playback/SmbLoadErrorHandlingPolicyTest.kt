package com.github.gbandszxc.tvmediaplayer.playback

import android.net.Uri
import androidx.media3.common.C
import androidx.media3.exoplayer.source.LoadEventInfo
import androidx.media3.exoplayer.source.MediaLoadData
import androidx.media3.exoplayer.upstream.LoadErrorHandlingPolicy
import java.io.FileNotFoundException
import java.net.SocketTimeoutException
import kotlin.random.Random
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class SmbLoadErrorHandlingPolicyTest {

    private fun errorInfo(errorCount: Int, failure: Throwable, uri: String = "smb://nas/a.flac"):
        LoadErrorHandlingPolicy.LoadErrorInfo {
        val loadEvent = LoadEventInfo(1L, androidx.media3.datasource.DataSpec(Uri.parse(uri)), Uri.parse(uri), emptyMap(), 0L, 0L, 0L)
        return LoadErrorHandlingPolicy.LoadErrorInfo(loadEvent, MediaLoadData(C.DATA_TYPE_MEDIA), java.io.IOException("io", failure), errorCount)
    }

    @Test
    fun nonRetriableFailuresReturnTimeUnset() {
        val policy = SmbLoadErrorHandlingPolicy()
        assertEquals(C.TIME_UNSET, policy.getRetryDelayMsFor(errorInfo(1, FileNotFoundException())))
    }

    @Test
    fun backoffIsExponentialCappedAt8SecondsWithJitter() {
        // 验证退避中心值 1 -> 2 -> 4 -> 8 -> 8 -> 8，抖动范围在 ±20% 内
        for (count in 1..10) {
            val expectedBase = minOf(1_000L shl (count - 1), 8_000L)
            val d = SmbLoadErrorHandlingPolicy.backoffDelayMs(count, Random(count))
            assertTrue("count=$count delay=$d should be near $expectedBase", d in (expectedBase * 0.8).toLong()..(expectedBase * 1.2).toLong())
        }
    }

    @Test
    fun stopsRetryingAfterTotalWindowExceeded() {
        var now = 10_000L
        val policy = SmbLoadErrorHandlingPolicy(
            elapsedRealtime = { now },
            networkGenerationProvider = { 1L },
            jitterRandom = Random(1),
            windowMs = 60_000L,
        )
        assertTrue(policy.getRetryDelayMsFor(errorInfo(1, SocketTimeoutException())) > 0)
        now += 50_000L
        assertTrue(policy.getRetryDelayMsFor(errorInfo(2, SocketTimeoutException())) > 0)
        now += 12_000L // now - first = 62s >= 60s
        assertEquals(C.TIME_UNSET, policy.getRetryDelayMsFor(errorInfo(3, SocketTimeoutException())))
        assertEquals(C.TIME_UNSET, policy.getRetryDelayMsFor(errorInfo(4, SocketTimeoutException())))

        // 模拟播放器恢复稳定播放后调用 resetWindow()，重新获得完整恢复窗口
        policy.resetWindow()
        now += 1_000L
        assertTrue(policy.getRetryDelayMsFor(errorInfo(1, SocketTimeoutException())) > 0)
    }

    @Test
    fun networkRecoveryGenerationAcceleratesRetryDelay() {
        var now = 0L
        var generation = 5L
        val policy = SmbLoadErrorHandlingPolicy(
            elapsedRealtime = { now },
            networkGenerationProvider = { generation },
            jitterRandom = Random(1),
        )
        // 第 6 次失败正常要退避 8s 量级
        val normal = policy.getRetryDelayMsFor(errorInfo(6, SocketTimeoutException()))
        assertTrue(normal in 6_400L..9_600L)
        // 期间网络恢复回调触发 generation + 1，下一次重试不再等 8s，而是缩短到 800ms
        generation += 1
        now += 50L
        assertEquals(SmbLoadErrorHandlingPolicy.MIN_NETWORK_RECOVERY_DELAY_MS, policy.getRetryDelayMsFor(errorInfo(7, SocketTimeoutException())))
    }
}
