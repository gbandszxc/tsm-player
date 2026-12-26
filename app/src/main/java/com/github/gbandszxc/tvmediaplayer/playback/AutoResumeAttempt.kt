package com.github.gbandszxc.tvmediaplayer.playback

import android.content.Context
import android.os.SystemClock
import android.util.Log
import androidx.media3.common.Player
import com.github.gbandszxc.tvmediaplayer.domain.model.SmbConfig
import com.github.gbandszxc.tvmediaplayer.ui.UiSettingsStore
import java.io.File
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** 只在首曲真正开始前持有队列。用户接管后，超时任务不能再清空播放器。 */
internal class AutoResumeAttempt(
    private val context: Context,
    private val player: Player,
    private val mode: AutoResumeMode,
    private val nowMs: () -> Long = SystemClock::elapsedRealtime,
    private val io: CoroutineDispatcher = Dispatchers.IO,
    private val onFinished: (failed: Boolean) -> Unit,
) {
    private val deadline = nowMs() + 90_000L
    private var job: Job? = null
    var installingQueue = false
        private set

    fun start(scope: CoroutineScope) {
        job = scope.launch(start = CoroutineStart.LAZY) {
            try {
                val snapshot = withContext(io) { LastPlaybackStore.load(context) }
                    ?: return@launch fail(AutoResumeStatus.NO_RECORD)
                val request = withContext(io) { LastPlaybackResumeBuilder.forAutoResume(snapshot) }
                    ?: return@launch fail(AutoResumeStatus.INVALID_QUEUE)
                val uri = request.mediaItems[request.startIndex].localConfiguration?.uri ?: return@launch fail()
                if (uri.scheme == "file") {
                    val file = File(requireNotNull(uri.path))
                    while (canContinue() && !withContext(io) { file.isFile && file.canRead() }) {
                        waitForNextCheck()
                    }
                }
                if (player.mediaItemCount != 0) return@launch relinquish()
                if (!canContinue()) return@launch expired()

                installingQueue = true
                try {
                    request.start(player, snapshot.sourceConfig ?: SmbConfig.Empty)
                } finally {
                    installingQueue = false
                }

                // SMB 由现有加载策略和恢复协调器重试，外层统一限制首次出声前的等待。
                while (canContinue()) waitForNextCheck()
                expired()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w("AutoResume", "Unable to restore playback", e)
                fail()
            }
        }
        job?.start()
    }

    private suspend fun waitForNextCheck() = delay((deadline - nowMs()).coerceIn(1L, 1_000L))

    fun canContinue(): Boolean = nowMs() < deadline && UiSettingsStore.autoResumeMode(context) == mode

    fun relinquish(status: AutoResumeStatus = AutoResumeStatus.INTERRUPTED) {
        status.record(context, mode)
        job?.cancel()
        onFinished(false)
    }

    fun expired() = fail(if (nowMs() >= deadline) AutoResumeStatus.TIMEOUT else AutoResumeStatus.INTERRUPTED)

    fun fail(status: AutoResumeStatus = AutoResumeStatus.FAILED) {
        status.record(context, mode)
        job?.cancel()
        onFinished(true)
    }
}
