package com.github.gbandszxc.tvmediaplayer.playback

import android.app.PendingIntent
import android.content.Intent
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSessionService
import com.github.gbandszxc.tvmediaplayer.history.PlayHistoryRepository
import com.github.gbandszxc.tvmediaplayer.history.PlayHistoryTrackFactory
import com.github.gbandszxc.tvmediaplayer.sleep.SleepAppExitController
import com.github.gbandszxc.tvmediaplayer.sleep.SleepDeviceController
import com.github.gbandszxc.tvmediaplayer.sleep.SleepTimerManager
import com.github.gbandszxc.tvmediaplayer.sleep.SleepTimerStore
import com.github.gbandszxc.tvmediaplayer.ui.PlaybackActivity
import com.github.gbandszxc.tvmediaplayer.ui.UiSettingsStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelChildren
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

class PlaybackService : MediaSessionService() {

    private var mediaSession: MediaSession? = null

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var sleepTimerJob: Job? = null
    private var networkMonitorJob: Job? = null
    private var recoveryCoordinator: SmbPlaybackRecoveryCoordinator? = null
    private var loadErrorHandlingPolicy: SmbLoadErrorHandlingPolicy? = null
    private var readyStabilityJob: Job? = null
    private lateinit var sleepTimerManager: SleepTimerManager
    private lateinit var sleepDeviceController: SleepDeviceController
    private val playHistoryRepository by lazy { PlayHistoryRepository(applicationContext) }

    /**
     * 监听歌曲切换事件，在服务侧（player 状态永远最新）立即保存快照。
     * 解决 MediaController 在 IPC 传播延迟期间 Activity.onStop() 读到旧 index 的问题。
     */
    private val snapshotListener = object : Player.Listener {
        override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
            recoveryCoordinator?.onMediaItemTransition()
            saveSnapshotFromPlayer()
            recordHistory(mediaItem)
        }

        override fun onPlaybackStateChanged(playbackState: Int) {
            val player = mediaSession?.player ?: return
            if (playbackState == Player.STATE_READY && player.playWhenReady) {
                recoveryCoordinator?.onPlaybackReady()
                scheduleStablePlaybackReset(player)
            } else {
                readyStabilityJob?.cancel()
                readyStabilityJob = null
            }
        }

        override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
            if (!playWhenReady) {
                recoveryCoordinator?.onUserPaused()
            }
        }

        override fun onPlayerError(error: PlaybackException) {
            recoveryCoordinator?.onPlayerError(error)
        }
    }

    override fun onCreate() {
        super.onCreate()
        sleepTimerManager = SleepTimerManager(SleepTimerStore(this))
        sleepDeviceController = SleepDeviceController(this)
        startSleepTimerChecker()

        SmbNetworkRecoveryMonitor.ensureStarted(this)
        SmbPlaybackRecoveryStatus.reset()

        val loadPolicy = SmbLoadErrorHandlingPolicy()
        loadErrorHandlingPolicy = loadPolicy
        val mediaSourceFactory = DefaultMediaSourceFactory(
            DefaultDataSource.Factory(this, SmbDataSource.Factory { PlaybackConfigStore.current() })
        ).setLoadErrorHandlingPolicy(loadPolicy)
        val player = ExoPlayer.Builder(this)
            .setMediaSourceFactory(mediaSourceFactory)
            .build()
            .apply {
            setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(C.USAGE_MEDIA)
                    .setContentType(C.AUDIO_CONTENT_TYPE_MUSIC)
                    .build(),
                true
            )
            addListener(snapshotListener)
        }

        mediaSession = MediaSession.Builder(this, player)
            .setSessionActivity(buildSessionActivity())
            .build()

        val coordinator = SmbPlaybackRecoveryCoordinator(
            scope = serviceScope,
            callbacks = object : SmbPlaybackRecoveryCoordinator.Callbacks {
                override fun currentPlayback(): SmbPlaybackRecoveryCoordinator.PlaybackSnapshot? {
                    val currentPlayer = mediaSession?.player ?: return null
                    val item = currentPlayer.currentMediaItem ?: return null
                    val key = item.localConfiguration?.uri?.toString() ?: item.mediaId
                    if (key.isBlank()) return null
                    return SmbPlaybackRecoveryCoordinator.PlaybackSnapshot(
                        mediaKey = key,
                        index = currentPlayer.currentMediaItemIndex,
                        positionMs = currentPlayer.currentPosition.coerceAtLeast(0L),
                        playWhenReady = currentPlayer.playWhenReady,
                    )
                }

                override fun performReconnect(snapshot: SmbPlaybackRecoveryCoordinator.PlaybackSnapshot) {
                    val currentPlayer = mediaSession?.player ?: return
                    val item = currentPlayer.currentMediaItem ?: return
                    val currentKey = item.localConfiguration?.uri?.toString() ?: item.mediaId
                    if (currentKey != snapshot.mediaKey || !currentPlayer.playWhenReady) return
                    // 淘汰可能已失效的旧 SMB 会话池，让这次重连走全新 TCP/SMB 握手
                    PlaybackConfigStore.current().takeIf { it.host.isNotBlank() }?.let(SmbContextFactory::evict)
                    currentPlayer.seekTo(snapshot.positionMs)
                    currentPlayer.prepare()
                    currentPlayer.play()
                }

                override fun onGaveUp() {
                    val currentPlayer = mediaSession?.player ?: return
                    currentPlayer.pause()
                    saveSnapshotFromPlayer(immediate = true)
                }
            }
        )
        recoveryCoordinator = coordinator

        networkMonitorJob = serviceScope.launch {
            var lastGeneration = SmbNetworkRecoveryMonitor.generation.value
            SmbNetworkRecoveryMonitor.generation.collect { generation ->
                if (generation != lastGeneration) {
                    lastGeneration = generation
                    coordinator.notifyNetworkRecovered()
                }
            }
        }
    }

    /**
     * 连续处于 STATE_READY 且播放意图为真满 15 秒后，重置 Media3 加载重试时间窗口。
     * 避免刚连上 1 秒又抖断时被当成“同一次未恢复的中断”继承已耗尽的重试预算。
     */
    private fun scheduleStablePlaybackReset(player: Player) {
        if (readyStabilityJob?.isActive == true) return
        val mediaIdAtStart = player.currentMediaItem?.mediaId
        readyStabilityJob = serviceScope.launch {
            delay(STABLE_PLAYBACK_RESET_DELAY_MS)
            val current = mediaSession?.player
            if (current != null &&
                current.playbackState == Player.STATE_READY &&
                current.playWhenReady &&
                current.currentMediaItem?.mediaId == mediaIdAtStart
            ) {
                loadErrorHandlingPolicy?.resetWindow()
            }
        }
    }

    private fun saveSnapshotFromPlayer(immediate: Boolean = false) {
        if (!UiSettingsStore.rememberLastPlayback(this)) return
        val player = mediaSession?.player ?: return
        if (player.mediaItemCount == 0) return
        val currentMediaId = player.currentMediaItem?.mediaId
            ?.let(PlaybackLocationResolver::normalizePath)
        val currentDirectoryPath = currentMediaId?.let(PlaybackLocationResolver::parentDirectory)
        val sourceConfig = PlaybackConfigStore.current().takeIf { it.host.isNotBlank() }
        val uris = buildList {
            repeat(player.mediaItemCount) { i ->
                player.getMediaItemAt(i).localConfiguration?.uri?.toString()?.let(::add)
            }
        }
        val ids = buildList {
            repeat(player.mediaItemCount) { i ->
                add(player.getMediaItemAt(i).mediaId)
            }
        }
        if (uris.isEmpty()) return
        val snapshot = LastPlaybackStore.Snapshot(
            queueUris = uris,
            queueMediaIds = ids,
            currentIndex = player.currentMediaItemIndex,
            positionMs = player.currentPosition.coerceAtLeast(0L),
            title = player.mediaMetadata.title?.toString().orEmpty(),
            artist = player.mediaMetadata.artist?.toString().orEmpty(),
            albumTitle = player.mediaMetadata.albumTitle?.toString().orEmpty(),
            currentMediaId = currentMediaId,
            currentDirectoryPath = currentDirectoryPath,
            sourceConnectionId = null,
            sourceConfig = sourceConfig
        )
        // 快照在主线程采集（ExoPlayer 状态只允许主线程读），写盘切到 IO 线程，
        // 避免每次切歌在主线程执行整队列 JSON 序列化 + SQLite 写入；
        // 睡眠定时等即将退出进程的场景必须同步落盘
        if (immediate) {
            LastPlaybackStore.save(this, snapshot)
        } else {
            serviceScope.launch(Dispatchers.IO) {
                LastPlaybackStore.save(this@PlaybackService, snapshot)
            }
        }
    }

    private fun recordHistory(mediaItem: MediaItem?) {
        mediaItem ?: return
        serviceScope.launch(Dispatchers.IO) {
            runCatching {
                playHistoryRepository.record(
                    PlayHistoryTrackFactory.fromMediaItem(
                        mediaItem = mediaItem,
                        sourceConfig = PlaybackConfigStore.current(),
                    )
                )
            }
        }
    }

    private fun startSleepTimerChecker() {
        sleepTimerJob?.cancel()
        sleepTimerJob = serviceScope.launch {
            while (isActive) {
                sleepTimerManager.executeIfDue {
                    executeSleepTimerAction()
                }
                delay(SLEEP_TIMER_CHECK_INTERVAL_MS)
            }
        }
    }

    private fun executeSleepTimerAction() {
        runCatching { saveSnapshotFromPlayer(immediate = true) }
        runCatching {
            mediaSession?.player?.run {
                pause()
                stop()
            }
        }
        runCatching { SleepAppExitController.finishAll() }
        runCatching { sleepDeviceController.sleepNow() }
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaSession? = mediaSession

    override fun onTaskRemoved(rootIntent: Intent?) {
        val player = mediaSession?.player
        if (player != null && !player.playWhenReady) {
            stopSelf()
        }
    }

    override fun onDestroy() {
        sleepTimerJob?.cancel()
        networkMonitorJob?.cancel()
        readyStabilityJob?.cancel()
        recoveryCoordinator?.dispose()
        recoveryCoordinator = null
        SmbNetworkRecoveryMonitor.stop()
        SmbPlaybackRecoveryStatus.reset()
        serviceScope.coroutineContext.cancelChildren()
        mediaSession?.run {
            player.release()
            release()
            mediaSession = null
        }
        super.onDestroy()
    }

    private fun buildSessionActivity(): PendingIntent {
        val intent = Intent(this, PlaybackActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP
        }
        return PendingIntent.getActivity(
            this,
            101,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
    }

    companion object {
        private const val SLEEP_TIMER_CHECK_INTERVAL_MS = 30_000L
        private const val STABLE_PLAYBACK_RESET_DELAY_MS = 15_000L
    }
}
