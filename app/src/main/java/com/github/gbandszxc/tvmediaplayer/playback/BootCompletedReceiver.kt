package com.github.gbandszxc.tvmediaplayer.playback

import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.SystemClock
import android.provider.Settings
import android.util.Log
import com.github.gbandszxc.tvmediaplayer.ui.UiSettingsStore
import kotlin.math.abs

enum class AutoResumeMode { OFF, APP, BOOT }

class BootCompletedReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Intent.ACTION_BOOT_COMPLETED || !isSupported(context)) return
        if (UiSettingsStore.autoResumeMode(context) != AutoResumeMode.BOOT) return
        if (!markCurrentBoot(context)) return
        if (SystemClock.elapsedRealtime() > BOOT_WINDOW_MS) {
            AutoResumeStatus.LATE_BOOT.record(context, AutoResumeMode.BOOT)
            return
        }
        if (!LastPlaybackStore.hasSnapshot(context)) {
            AutoResumeStatus.NO_RECORD.record(context, AutoResumeMode.BOOT)
            return
        }
        PlaybackService.requestAutoResume(context, AutoResumeMode.BOOT)
    }

    companion object {
        private const val BOOT_WINDOW_MS = 10 * 60_000L

        fun isSupported(context: Context): Boolean =
            Build.VERSION.SDK_INT < 35 || context.applicationInfo.targetSdkVersion < 35

        fun isEnabled(context: Context): Boolean =
            context.packageManager.getComponentEnabledSetting(ComponentName(context, BootCompletedReceiver::class.java)) ==
                PackageManager.COMPONENT_ENABLED_STATE_ENABLED

        fun setEnabled(context: Context, enabled: Boolean): Boolean {
            if (enabled && !isSupported(context)) return false
            if (enabled) markCurrentBoot(context)
            return try {
                context.packageManager.setComponentEnabledSetting(
                    ComponentName(context, BootCompletedReceiver::class.java),
                    if (enabled) PackageManager.COMPONENT_ENABLED_STATE_ENABLED
                    else PackageManager.COMPONENT_ENABLED_STATE_DEFAULT,
                    // 默认异步写入，用户切换后立即断电可能丢失接收器的启用状态。
                    if (enabled && Build.VERSION.SDK_INT >= 30) {
                        PackageManager.DONT_KILL_APP or PackageManager.SYNCHRONOUS
                    } else PackageManager.DONT_KILL_APP,
                )
                true
            } catch (e: RuntimeException) {
                Log.w("BootCompletedReceiver", "Cannot change receiver state", e)
                false
            }
        }

        // 启用时和从桌面打开时也记下本次启动，避免强行停止后补发广播触发播放。
        @Synchronized
        fun markCurrentBoot(context: Context): Boolean {
            val prefs = context.getSharedPreferences("boot_completed", Context.MODE_PRIVATE)
            val count = if (Build.VERSION.SDK_INT >= 24) {
                Settings.Global.getInt(context.contentResolver, Settings.Global.BOOT_COUNT, -1)
            } else -1
            val bootTime = System.currentTimeMillis() - SystemClock.elapsedRealtime()
            val duplicate = if (count >= 0) {
                count == prefs.getInt("count", -1)
            } else {
                abs(bootTime - prefs.getLong("boot_time", 0)) < 60_000L
            }
            if (duplicate) return false
            return prefs.edit().putInt("count", count).putLong("boot_time", bootTime).commit()
        }
    }
}
