package com.github.gbandszxc.tvmediaplayer.playback

import androidx.media3.common.C
import androidx.media3.common.PlaybackException
import androidx.media3.datasource.BaseDataSource
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import com.github.gbandszxc.tvmediaplayer.domain.model.SmbConfig
import java.io.IOException
import jcifs.smb.SmbFile
import jcifs.smb.SmbRandomAccessFile

class SmbDataSource(
    private val configProvider: () -> SmbConfig,
) : BaseDataSource(false) {

    private var dataSpec: DataSpec? = null
    private var randomAccessFile: SmbRandomAccessFile? = null
    private var bytesRemaining: Long = 0
    private var opened = false

    private val prefetchBuffer = SmbPrefetchBuffer()

    override fun open(dataSpec: DataSpec): Long {
        val uri = dataSpec.uri
        if (!uri.scheme.equals("smb", ignoreCase = true)) {
            throw PlaybackException(
                "Unsupported URI scheme: ${uri.scheme}",
                null,
                PlaybackException.ERROR_CODE_IO_UNSPECIFIED
            )
        }
        // 重开前先清理可能残留的旧预读线程与 RAF（Media3 在重试失败后通常会 close，这里做好防御）。
        closeInternal(notifyEnded = false)
        transferInitializing(dataSpec)
        this.dataSpec = dataSpec

        try {
            val context = SmbContextFactory.build(configProvider())
            val file = SmbFile(uri.toString(), context)
            val raf = SmbRandomAccessFile(file, "r")
            randomAccessFile = raf

            if (dataSpec.position > 0) {
                raf.seek(dataSpec.position)
            }

            val fileLength = raf.length()
            bytesRemaining = if (dataSpec.length != C.LENGTH_UNSET.toLong()) {
                dataSpec.length
            } else {
                fileLength - dataSpec.position
            }

            if (bytesRemaining < 0) {
                throw IOException("Invalid read range: position=${dataSpec.position}, length=$fileLength")
            }

            prefetchBuffer.start(bytesRemaining) { buf, offset, length ->
                raf.read(buf, offset, length)
            }

            opened = true
            transferStarted(dataSpec)
            return bytesRemaining
        } catch (e: Exception) {
            runCatching { randomAccessFile?.close() }
            randomAccessFile = null
            throw SmbDataSourceOpenFailurePolicy.wrapOpenFailure(uri.toString(), e)
        }
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        if (length == 0) return 0
        if (bytesRemaining == 0L) return C.RESULT_END_OF_INPUT
        val n = prefetchBuffer.read(buffer, offset, minOf(length.toLong(), bytesRemaining).toInt())
        if (n == SmbPrefetchBuffer.RESULT_END_OF_INPUT) {
            bytesRemaining = 0L
            return C.RESULT_END_OF_INPUT
        }
        bytesRemaining -= n
        bytesTransferred(n)
        return n
    }

    override fun getUri() = dataSpec?.uri

    override fun close() {
        closeInternal(notifyEnded = true)
    }

    private fun closeInternal(notifyEnded: Boolean) {
        prefetchBuffer.cancel()
        try {
            randomAccessFile?.close()
        } finally {
            randomAccessFile = null
            dataSpec = null
            bytesRemaining = 0
            if (opened) {
                opened = false
                if (notifyEnded) {
                    transferEnded()
                }
            }
        }
    }

    class Factory(
        private val configProvider: () -> SmbConfig
    ) : DataSource.Factory {
        override fun createDataSource(): DataSource = SmbDataSource(configProvider)
    }
}
