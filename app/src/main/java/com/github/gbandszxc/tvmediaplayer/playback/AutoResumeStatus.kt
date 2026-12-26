package com.github.gbandszxc.tvmediaplayer.playback

import android.content.Context
import androidx.annotation.StringRes
import com.github.gbandszxc.tvmediaplayer.R

/** 只保留最近的处理结果，电视无需接入 ADB 即可排查，不保存文件名、地址或凭据。 */
internal enum class AutoResumeStatus(@StringRes val message: Int) {
    WAITING_APP(R.string.resume_waiting_app),
    WAITING_BOOT(R.string.resume_waiting_boot),
    NO_BROADCAST(R.string.resume_no_broadcast),
    LATE_BOOT(R.string.resume_late_boot),
    STARTING(R.string.resume_starting),
    BLOCKED(R.string.resume_blocked),
    NO_RECORD(R.string.resume_no_record),
    INVALID_QUEUE(R.string.resume_invalid_queue),
    EXISTING_QUEUE(R.string.resume_existing_queue),
    TIMEOUT(R.string.resume_timeout),
    INTERRUPTED(R.string.resume_interrupted),
    FAILED(R.string.resume_failed),
    PLAYING(R.string.resume_playing);

    fun record(context: Context, mode: AutoResumeMode) {
        preferences(context).edit().putString(mode.name, name).apply()
    }

    companion object {
        private fun preferences(context: Context) =
            context.getSharedPreferences("auto_resume_status", Context.MODE_PRIVATE)

        fun latest(context: Context, mode: AutoResumeMode): AutoResumeStatus {
            val value = preferences(context).getString(mode.name, null)
            return entries.firstOrNull { it.name == value }
                ?: if (mode == AutoResumeMode.BOOT) WAITING_BOOT else WAITING_APP
        }
    }
}
