package com.github.gbandszxc.tvmediaplayer.playback

import java.io.FileNotFoundException
import java.io.IOException

object SmbDataSourceOpenFailurePolicy {
    fun wrapOpenFailure(uri: String, failure: Throwable): IOException {
        val message = "Failed to open SMB stream: $uri"
        return if (isFileNotFound(failure)) {
            FileNotFoundException(message).apply { initCause(failure) }
        } else {
            IOException(message, failure)
        }
    }

    /**
     * 将流读取/预读异常统一包装为 IOException，并保留原始 cause 链供重试策略与失效歌曲策略识别。
     */
    fun asStreamIOException(message: String, cause: Throwable? = null): IOException {
        if (cause is IOException && cause.message?.startsWith(message) == true) return cause
        return if (cause != null) IOException(message, cause) else IOException(message)
    }

    fun isFileNotFound(failure: Throwable): Boolean =
        failure.causeChain().any { throwable ->
            throwable is FileNotFoundException || throwable.message.isFileNotFoundMessage()
        }

    private fun String?.isFileNotFoundMessage(): Boolean {
        val message = this?.lowercase().orEmpty()
        return listOf(
            "status_object_name_not_found",
            "status_object_path_not_found",
            "object name not found",
            "object path not found",
            "file not found",
            "cannot find the file",
            "cannot find the path",
            "no such file",
        ).any { it in message }
    }

    private fun Throwable.causeChain(): Sequence<Throwable> = sequence {
        var current: Throwable? = this@causeChain
        while (current != null) {
            yield(current)
            current = current.cause
        }
    }
}
