package com.github.gbandszxc.tvmediaplayer.playback

import androidx.media3.common.ParserException
import androidx.media3.common.PlaybackException
import androidx.media3.datasource.DataSourceException
import java.io.FileNotFoundException
import java.io.IOException
import java.io.InterruptedIOException
import java.net.ConnectException
import java.net.NoRouteToHostException
import java.net.PortUnreachableException
import java.net.SocketException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import jcifs.smb.SmbAuthException
import jcifs.smb.SmbException

/**
 * SMB 流媒体加载/播放错误的可重试性判断。
 * 只把网络/传输/超时类瞬时错误判为可重试；文件不存在、认证失败、解析失败不自动重试，
 * 避免在密码错误或文件被删除时无限重试或误触发“移除失效收藏”。
 */
object SmbRetryableErrorPolicy {

    fun isRetryable(failure: Throwable?): Boolean {
        if (failure == null) return false
        for (cause in failure.causeChain()) {
            if (isNonRetriableNode(cause)) return false
        }
        for (cause in failure.causeChain()) {
            if (isRetriableNode(cause)) return true
        }
        return false
    }

    fun isRetryablePlaybackError(error: PlaybackException): Boolean =
        isRetryable(error.cause ?: error)

    private fun isNonRetriableNode(cause: Throwable): Boolean {
        if (cause is FileNotFoundException) return true
        if (SmbDataSourceOpenFailurePolicy.isFileNotFound(cause)) return true
        if (cause is ParserException) return true
        if (cause is SmbAuthException) return true
        if (cause is InterruptedIOException && cause !is SocketTimeoutException) return true
        if (cause is DataSourceException && DataSourceException.isCausedByPositionOutOfRange(cause)) {
            return true
        }
        if (cause is PlaybackException && cause.errorCode == PlaybackException.ERROR_CODE_IO_FILE_NOT_FOUND) {
            return true
        }
        val msg = cause.message?.lowercase().orEmpty()
        if (
            "logon failure" in msg ||
            "access is denied" in msg ||
            "access denied" in msg ||
            "status_logon_failure" in msg ||
            "status_access_denied" in msg
        ) {
            return true
        }
        return false
    }

    private fun isRetriableNode(cause: Throwable): Boolean {
        if (cause is SocketTimeoutException ||
            cause is UnknownHostException ||
            cause is ConnectException ||
            cause is NoRouteToHostException ||
            cause is PortUnreachableException ||
            cause is SocketException
        ) {
            return true
        }
        if (cause is jcifs.util.transport.TransportException) return true
        if (cause is SmbException) {
            // jcifs 把底层 socket 断开/传输失败包装为 SmbException；认证/路径不存在已在上面排除。
            return true
        }
        val msg = cause.message?.lowercase().orEmpty()
        if (msg.isBlank()) return false
        return RETRIABLE_MESSAGE_HINTS.any { it in msg }
    }

    private fun Throwable.causeChain(): Sequence<Throwable> = sequence {
        var current: Throwable? = this@causeChain
        while (current != null) {
            yield(current)
            current = current.cause
        }
    }

    private val RETRIABLE_MESSAGE_HINTS = listOf(
        "connection reset",
        "connection closed",
        "connection aborted",
        "broken pipe",
        "socket closed",
        "socket exception",
        "transport",
        "timed out",
        "timeout",
        "read timeout",
        "connect timeout",
        "unexpected end of stream",
        "unexpected end of file",
        "premature eof",
        "stream closed",
        "network is unreachable",
        "no route to host",
        "failed to connect",
        "smb read failed",
        "smb open failed",
        "smb prefetch stalled",
        "software caused connection abort",
    )
}
