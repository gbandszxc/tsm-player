package com.github.gbandszxc.tvmediaplayer.playback

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.util.Log
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * 监听 Android 网络链路恢复事件，用于加速 SMB 播放恢复重试。
 * 仅作为「加速器」：路由器只重启 WAN/SMB 服务而局域网链路未断时不会触发回调，
 * 因此定时指数退避始终独立保底。
 */
object SmbNetworkRecoveryMonitor {

    private const val TAG = "SmbNetworkMonitor"

    private val _generation = MutableStateFlow(0L)
    val generation: StateFlow<Long> = _generation.asStateFlow()

    @Volatile
    private var appContext: Context? = null

    @Volatile
    private var connectivityManager: ConnectivityManager? = null

    @Volatile
    private var callback: ConnectivityManager.NetworkCallback? = null

    @Synchronized
    fun ensureStarted(context: Context) {
        if (callback != null) return
        val app = context.applicationContext
        val cm = app.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return
        val request = NetworkRequest.Builder()
            .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
            .build()
        val cb = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) {
                notifyNetworkAvailable()
            }

            override fun onCapabilitiesChanged(network: Network, networkCapabilities: NetworkCapabilities) {
                if (networkCapabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)) {
                    notifyNetworkAvailable()
                }
            }

            override fun onLost(network: Network) {
                Log.d(TAG, "Network lost, SMB playback recovery will rely on backoff timer")
            }
        }
        runCatching {
            cm.registerNetworkCallback(request, cb)
            appContext = app
            connectivityManager = cm
            callback = cb
        }.onFailure {
            Log.w(TAG, "Failed to register network callback", it)
        }
    }

    @Synchronized
    fun stop() {
        val cb = callback ?: return
        runCatching { connectivityManager?.unregisterNetworkCallback(cb) }
        callback = null
        connectivityManager = null
        appContext = null
    }

    internal fun notifyNetworkAvailable() {
        _generation.value = _generation.value + 1
    }
}
