package com.github.gbandszxc.tvmediaplayer.playback

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.session.DefaultMediaNotificationProvider
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSessionService
import com.github.gbandszxc.tvmediaplayer.R
import com.github.gbandszxc.tvmediaplayer.history.PlayHistoryRepository
import com.github.gbandszxc.tvmediaplayer.history.PlayHistoryTrackFactory
import com.github.gbandszxc.tvmediaplayer.sleep.SleepAppExitController
import com.github.gbandszxc.tvmediaplayer.sleep.SleepDeviceController
import com.github.gbandszxc.tvmediaplayer.sleep.SleepTimerManager
import com.github.gbandszxc.tvmediaplayer.sleep.SleepTimerStartup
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
import kotlinx.coroutines.withContext

class PlaybackService : MediaSessionService() {

    private var mediaSession: MediaSession? = null

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var sleepTimerJob: Job? = null
    private var networkMonitorJob: Job? = null
    private var recoveryCoordinator: SmbPlaybackRecoveryCoordinator? = null
    private var loadErrorHandlingPolicy: SmbLoadErrorHandlingPolicy? = null
    private var readyStabilityJob: Job? = null
    private var progressJob: Job? = null
    private var autoResume: AutoResumeAttempt? = null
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
            if (autoResume?.installingQueue == true) return
            autoResume?.relinquish()
            saveSnapshotFromPlayer()
            recordHistory(mediaItem)
        }

        override fun onIsPlayingChanged(isPlaying: Boolean) {
            progressJob?.cancel()
            if (!isPlaying) return
            val player = mediaSession?.player ?: return
            autoResume?.let {
                if (!it.canContinue()) {
                    it.expired()
                    return
                }
                it.relinquish(AutoResumeStatus.PLAYING)
                saveSnapshotFromPlayer()
                recordHistory(player.currentMediaItem)
            }
            progressJob = serviceScope.launch {
                while (isActive) {
                    delay(30_000L)
                    val uri = player.currentMediaItem?.localConfiguration?.uri?.toString() ?: continue
                    val index = player.currentMediaItemIndex
                    val position = player.currentPosition
                    withContext(Dispatchers.IO) {
                        if (UiSettingsStore.rememberLastPlayback(this@PlaybackService)) {
                            LastPlaybackStore.saveProgress(this@PlaybackService, uri, index, position)
                        }
                    }
                }
            }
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
                autoResume?.relinquish()
            }
        }

        override fun onPlayerError(error: PlaybackException) {
            if (autoResume != null && !SmbRetryableErrorPolicy.isRetryablePlaybackError(error)) {
                autoResume?.fail()
                return
            }
            recoveryCoordinator?.onPlayerError(error)
        }
    }

    override fun onCreate() {
        super.onCreate()
        SleepTimerStartup.clearActiveTimerOnProcessStart(this)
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

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action != autoResumeAction) return super.onStartCommand(intent, flags, startId)
        val session = requireNotNull(mediaSession)
        val player = session.player
        val boot = intent.getBooleanExtra(EXTRA_BOOT, false)
        val mode = if (boot) AutoResumeMode.BOOT else AutoResumeMode.APP
        try {
            if (autoResume != null || player.mediaItemCount != 0) {
                if (autoResume == null) AutoResumeStatus.EXISTING_QUEUE.record(this, mode)
                // 迟到的开机请求也必须满足前台服务启动约定，不能重置已有队列。
                if (boot && !isPlaybackOngoing && autoResume == null) {
                    showStartupNotification()
                    stopStartup()
                    onUpdateNotification(session, false)
                }
                return START_NOT_STICKY
            }
            if (boot) showStartupNotification()
            // 开机没有界面端 MediaController 绑定，也要让 Media3 接管会话及媒体通知。
            if (!isSessionAdded(session)) addSession(session)
            val attempt = AutoResumeAttempt(this, player, mode) { failed ->
                autoResume = null
                if (failed) {
                    recoveryCoordinator?.onUserPaused()
                    player.pause()
                    player.stop()
                    player.clearMediaItems()
                    loadErrorHandlingPolicy?.resetWindow()
                    stopStartup()
                }
            }
            autoResume = attempt
            attempt.start(serviceScope)
        } catch (e: RuntimeException) {
            Log.w("PlaybackService", "Auto resume unavailable", e)
            AutoResumeStatus.FAILED.record(this, mode)
            stopStartup()
        }
        return START_NOT_STICKY
    }

    private fun showStartupNotification() {
        val channelId = DefaultMediaNotificationProvider.DEFAULT_CHANNEL_ID
        if (Build.VERSION.SDK_INT >= 26) {
            val manager = getSystemService(NotificationManager::class.java)
            val name = getString(DefaultMediaNotificationProvider.DEFAULT_CHANNEL_NAME_RESOURCE_ID)
            manager.createNotificationChannel(NotificationChannel(channelId, name, NotificationManager.IMPORTANCE_LOW))
        }
        val notification = NotificationCompat.Builder(this, channelId)
            .setSmallIcon(R.drawable.ic_tag_music)
            .setContentTitle(getString(R.string.app_name))
            .setContentText(getString(R.string.playback_resuming))
            .setSilent(true)
            .setOngoing(true)
            .build()
        startForeground(DefaultMediaNotificationProvider.DEFAULT_NOTIFICATION_ID, notification)
    }

    private fun stopStartup() {
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaSession? = mediaSession

    override fun onTaskRemoved(rootIntent: Intent?) {
        val player = mediaSession?.player
        if (player != null && !player.playWhenReady) {
            stopSelf()
        }
    }

    override fun onDestroy() {
        autoResume?.relinquish()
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
        // 服务允许外部媒体控制器绑定，内部自动续播命令只接受本进程生成的 action。
        private val autoResumeAction = java.util.UUID.randomUUID().toString()
        private const val EXTRA_BOOT = "boot"

        fun requestAutoResume(context: Context, mode: AutoResumeMode) {
            if (mode == AutoResumeMode.OFF) return
            AutoResumeStatus.STARTING.record(context, mode)
            val intent = Intent(context, PlaybackService::class.java)
                .setAction(autoResumeAction)
                .putExtra(EXTRA_BOOT, mode == AutoResumeMode.BOOT)
            try {
                if (mode == AutoResumeMode.BOOT) ContextCompat.startForegroundService(context, intent)
                else context.startService(intent)
            } catch (e: RuntimeException) {
                Log.w("PlaybackService", "System rejected auto resume", e)
                AutoResumeStatus.BLOCKED.record(context, mode)
            }
        }

        private const val SLEEP_TIMER_CHECK_INTERVAL_MS = 30_000L
        private const val STABLE_PLAYBACK_RESET_DELAY_MS = 15_000L
    }
}
