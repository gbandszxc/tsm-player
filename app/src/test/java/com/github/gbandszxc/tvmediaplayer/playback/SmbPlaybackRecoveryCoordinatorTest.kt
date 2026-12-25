package com.github.gbandszxc.tvmediaplayer.playback

import androidx.media3.common.PlaybackException
import java.io.FileNotFoundException
import java.net.SocketTimeoutException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
class SmbPlaybackRecoveryCoordinatorTest {

    @Before
    fun setUp() {
        SmbPlaybackRecoveryStatus.reset()
    }

    private fun testException(cause: Throwable) = PlaybackException("error", cause, PlaybackException.ERROR_CODE_IO_UNSPECIFIED)

    private class FakeCallbacks(
        var snapshot: SmbPlaybackRecoveryCoordinator.PlaybackSnapshot? = SmbPlaybackRecoveryCoordinator.PlaybackSnapshot("smb://nas/a.flac", 0, 12_345L, true),
    ) : SmbPlaybackRecoveryCoordinator.Callbacks {
        val reconnects = mutableListOf<SmbPlaybackRecoveryCoordinator.PlaybackSnapshot>()
        var gaveUp = 0

        override fun currentPlayback() = snapshot

        override fun performReconnect(snapshot: SmbPlaybackRecoveryCoordinator.PlaybackSnapshot) {
            reconnects += snapshot
        }

        override fun onGaveUp() {
            gaveUp++
            snapshot = snapshot?.copy(playWhenReady = false)
        }
    }

    private fun TestScope.newCoordinator(
        callbacks: FakeCallbacks,
        maxWindowMs: Long = 120_000L,
        delays: LongArray = longArrayOf(2_000L, 5_000L, 10_000L),
    ): Pair<SmbPlaybackRecoveryCoordinator, () -> Long> {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val scope = TestScope(dispatcher)
        val coordinator = SmbPlaybackRecoveryCoordinator(
            scope = scope,
            callbacks = callbacks,
            nowMs = {
                val current = testScheduler.currentTime
                current
            },
            delaysMs = delays,
            maxWindowMs = maxWindowMs,
            attemptTimeoutMs = 30_000L,
        )
        return coordinator to { testScheduler.currentTime }
    }

    @Test
    fun ignoresNonRetryableErrorsAndUserPausedState() = runTest {
        val callbacks = FakeCallbacks()
        val (coordinator) = newCoordinator(callbacks)
        coordinator.onPlayerError(testException(FileNotFoundException()))
        advanceUntilIdle()
        assertTrue(callbacks.reconnects.isEmpty())

        callbacks.snapshot = callbacks.snapshot?.copy(playWhenReady = false)
        coordinator.onPlayerError(testException(SocketTimeoutException()))
        advanceUntilIdle()
        assertTrue(callbacks.reconnects.isEmpty())
        assertTrue(SmbPlaybackRecoveryStatus.state.value is SmbPlaybackRecoveryState.Idle)
        coordinator.dispose()
    }

    @Test
    fun retriesWithBackoffAndStopsOnReadyWithoutResettingQueue() = runTest {
        val callbacks = FakeCallbacks()
        val (coordinator) = newCoordinator(callbacks)
        coordinator.onPlayerError(testException(SocketTimeoutException()))

        // 第一次退避 2s 后立即触发 performReconnect
        advanceTimeBy(1_999L)
        assertEquals(0, callbacks.reconnects.size)
        advanceTimeBy(2L)
        assertEquals(1, callbacks.reconnects.size)
        assertEquals(12_345L, callbacks.reconnects.first().positionMs)
        assertTrue(SmbPlaybackRecoveryStatus.state.value is SmbPlaybackRecoveryState.Reconnecting)

        // 网络恢复，播放器自行进入 READY
        coordinator.onPlaybackReady()
        advanceUntilIdle()
        assertTrue(SmbPlaybackRecoveryStatus.state.value is SmbPlaybackRecoveryState.Recovered)
        assertEquals(1, callbacks.reconnects.size)
        coordinator.dispose()
    }

    @Test
    fun networkRecoverySignalSkipsLongBackoffImmediately() = runTest {
        val callbacks = FakeCallbacks()
        val (coordinator) = newCoordinator(callbacks)
        coordinator.onPlayerError(testException(SocketTimeoutException()))
        // 第一次退避中，网络恢复事件到来 -> 在 2s 退避未到期前立即发起第一次重连
        advanceTimeBy(100L)
        coordinator.notifyNetworkRecovered()
        testScheduler.runCurrent()
        assertEquals(1, callbacks.reconnects.size)
        coordinator.dispose()
    }

    @Test
    fun userPauseCancelsPendingRecovery() = runTest {
        val callbacks = FakeCallbacks()
        val (coordinator) = newCoordinator(callbacks)
        coordinator.onPlayerError(testException(SocketTimeoutException()))
        advanceTimeBy(500L)
        assertTrue(coordinator.isRecovering)
        callbacks.snapshot = callbacks.snapshot?.copy(playWhenReady = false)
        coordinator.onUserPaused()
        advanceUntilIdle()
        assertFalse(coordinator.isRecovering)
        assertTrue(callbacks.reconnects.isEmpty())
        assertTrue(SmbPlaybackRecoveryStatus.state.value is SmbPlaybackRecoveryState.Idle)
        coordinator.dispose()
    }

    @Test
    fun givesUpAfterMaxWindowAndPausesPlayer() = runTest {
        val callbacks = FakeCallbacks()
        val (coordinator) = newCoordinator(callbacks, maxWindowMs = 25_000L, delays = longArrayOf(2_000L, 3_000L))
        coordinator.onPlayerError(testException(SocketTimeoutException()))
        // 足够跑完整个 25s 预算 + 若干 30s 超时
        advanceTimeBy(120_000L)
        advanceUntilIdle()
        assertTrue(callbacks.gaveUp >= 1)
        assertFalse(coordinator.isRecovering)
        assertTrue(SmbPlaybackRecoveryStatus.state.value is SmbPlaybackRecoveryState.GaveUp)
        coordinator.dispose()
    }
}
