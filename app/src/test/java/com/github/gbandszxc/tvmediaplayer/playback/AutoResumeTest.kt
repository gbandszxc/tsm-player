package com.github.gbandszxc.tvmediaplayer.playback

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.provider.Settings
import androidx.media3.exoplayer.ExoPlayer
import com.github.gbandszxc.tvmediaplayer.domain.model.SmbConfig
import com.github.gbandszxc.tvmediaplayer.ui.UiSettingsStore
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.shadows.ShadowSystemClock
import java.time.Duration

@RunWith(RobolectricTestRunner::class)
class AutoResumeTest {
    private val app = RuntimeEnvironment.getApplication()
    private val receiver = ComponentName(app, BootCompletedReceiver::class.java)
    private val snapshot = LastPlaybackStore.Snapshot(
        queueUris = listOf("file:/Music/A.mp3", "file:/Music/B%20C.FLAC"),
        queueMediaIds = listOf("Music/A.mp3", "Music/B C.FLAC"),
        currentIndex = 1,
        positionMs = 42_000L,
        title = "B C",
    )

    @Test
    fun onlyBootModeEnablesReceiverAndDisablingMemoryClearsOptIn() {
        assertEquals(AutoResumeMode.OFF, UiSettingsStore.autoResumeMode(app))
        assertFalse(app.packageManager.getReceiverInfo(receiver, PackageManager.MATCH_DISABLED_COMPONENTS).enabled)
        assertTrue(UiSettingsStore.setAutoResumeMode(app, AutoResumeMode.BOOT))
        assertEquals(PackageManager.COMPONENT_ENABLED_STATE_ENABLED, app.packageManager.getComponentEnabledSetting(receiver))
        assertTrue(UiSettingsStore.setAutoResumeMode(app, AutoResumeMode.APP))
        assertEquals(PackageManager.COMPONENT_ENABLED_STATE_DEFAULT, app.packageManager.getComponentEnabledSetting(receiver))
        assertTrue(UiSettingsStore.setAutoResumeMode(app, AutoResumeMode.BOOT))
        UiSettingsStore.setRememberLastPlayback(app, false)
        assertEquals(PackageManager.COMPONENT_ENABLED_STATE_DEFAULT, app.packageManager.getComponentEnabledSetting(receiver))
        assertFalse(UiSettingsStore.setAutoResumeMode(app, AutoResumeMode.APP))
        UiSettingsStore.setRememberLastPlayback(app, true)
        assertEquals(AutoResumeMode.OFF, UiSettingsStore.autoResumeMode(app))
    }

    @Test
    fun bootIsConsumedOnceAndLateDeliveryOrWakeIsIgnored() {
        val boot = Intent(Intent.ACTION_BOOT_COMPLETED)
        val receiver = BootCompletedReceiver()
        LastPlaybackStore.save(app, snapshot)
        Settings.Global.putInt(app.contentResolver, Settings.Global.BOOT_COUNT, 10)
        UiSettingsStore.setAutoResumeMode(app, AutoResumeMode.BOOT)
        receiver.onReceive(app, boot)
        assertNull(shadowOf(app).nextStartedService)
        Settings.Global.putInt(app.contentResolver, Settings.Global.BOOT_COUNT, 11)
        receiver.onReceive(app, Intent(Intent.ACTION_SCREEN_ON))
        assertNull(shadowOf(app).nextStartedService)
        receiver.onReceive(app, boot)
        assertEquals(ComponentName(app, PlaybackService::class.java), shadowOf(app).nextStartedService.component)
        receiver.onReceive(app, boot)
        assertNull(shadowOf(app).nextStartedService)
        Settings.Global.putInt(app.contentResolver, Settings.Global.BOOT_COUNT, 12)
        ShadowSystemClock.advanceBy(Duration.ofMinutes(11))
        receiver.onReceive(app, boot)
        assertNull(shadowOf(app).nextStartedService)
    }

    @Test
    fun noSnapshotDoesNotStartForegroundService() {
        Settings.Global.putInt(app.contentResolver, Settings.Global.BOOT_COUNT, 10)
        UiSettingsStore.setAutoResumeMode(app, AutoResumeMode.BOOT)
        Settings.Global.putInt(app.contentResolver, Settings.Global.BOOT_COUNT, 11)
        BootCompletedReceiver().onReceive(app, Intent(Intent.ACTION_BOOT_COMPLETED))
        assertNull(shadowOf(app).nextStartedService)
    }

    @Test
    fun restoresAudioOnlyWithValidSourceAndIndex() {
        val request = requireNotNull(LastPlaybackResumeBuilder.forAutoResume(snapshot))
        assertEquals(1, request.startIndex)
        assertEquals(42_000L, request.positionMs)
        assertEquals(snapshot.queueMediaIds, request.mediaItems.map { it.mediaId })
        assertNull(LastPlaybackResumeBuilder.forAutoResume(snapshot.copy(currentIndex = 2)))
        for (uri in listOf("file:/a.mkv", "https://host/a.mp3", "smb://nas/music/a.mp3")) {
            val mixed = snapshot.copy(queueUris = listOf(uri, snapshot.queueUris.last()))
            assertNull(LastPlaybackResumeBuilder.forAutoResume(mixed))
        }
        val smb = snapshot.copy(
            queueUris = listOf("smb://nas/music/a.mp3", "smb://nas/music/b.wav"),
            sourceConfig = SmbConfig.Empty.copy(host = "nas"),
        )
        assertEquals(2, LastPlaybackResumeBuilder.forAutoResume(smb)?.mediaItems?.size)
    }

    @Test
    @OptIn(ExperimentalCoroutinesApi::class)
    fun missingFileTimesOutAndUserTakeoverCancelsTheDeadline() = runTest {
        UiSettingsStore.setAutoResumeMode(app, AutoResumeMode.APP)
        LastPlaybackStore.save(app, snapshot)
        val player = ExoPlayer.Builder(app).build()
        val failures = mutableListOf<Boolean>()
        fun attempt() = AutoResumeAttempt(
            context = app,
            player = player,
            mode = AutoResumeMode.APP,
            nowMs = { testScheduler.currentTime },
            io = StandardTestDispatcher(testScheduler),
            onFinished = { failures.add(it) },
        )
        try {
            attempt().start(this)
            advanceTimeBy(90_000)
            assertTrue(failures.isEmpty())
            runCurrent()
            assertEquals(listOf(true), failures)
            val next = attempt()
            next.start(this)
            advanceTimeBy(10_000)
            next.relinquish()
            advanceTimeBy(100_000)
            assertEquals(listOf(true, false), failures)
            assertEquals(0, player.mediaItemCount)
        } finally {
            player.release()
        }
    }

    @Test
    fun checkpointOnlyUpdatesTheMatchingTrackAndDoesNotRecreateClearedData() {
        LastPlaybackStore.save(app, snapshot)
        LastPlaybackStore.saveProgress(app, snapshot.queueUris.last(), 1, 64_000L)
        LastPlaybackStore.saveProgress(app, snapshot.queueUris.first(), 1, 75_000L)
        LastPlaybackStore.saveProgress(app, snapshot.queueUris.last(), 0, 85_000L)
        val saved = requireNotNull(LastPlaybackStore.load(app))
        assertEquals(64_000L, saved.positionMs)
        assertEquals(snapshot.queueUris, saved.queueUris)
        app.getSharedPreferences("last_playback", Context.MODE_PRIVATE).edit()
            .putString("queue_uris", """["file:/old.mp3"]""").apply()
        LastPlaybackStore.clear(app)
        LastPlaybackStore.saveProgress(app, snapshot.queueUris.last(), 1, 90_000L)
        assertNull(LastPlaybackStore.load(app))
    }
}
