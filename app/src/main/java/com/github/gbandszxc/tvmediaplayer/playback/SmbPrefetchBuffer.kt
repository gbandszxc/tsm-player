package com.github.gbandszxc.tvmediaplayer.playback

import java.io.IOException
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import kotlin.math.min

/**
 * SMB 预读队列与消费侧读取缓冲（从 [SmbDataSource] 抽出以便独立测试）。
 *
 * 核心契约：
 * - 只有字节流完整消费到声明的末尾时才返回 [RESULT_END_OF_INPUT]；
 * - 底层读取抛异常、提前返回 -1（文件被截断）或单次轮询超时（预读线程卡死/退出），
 *   一律抛出 [IOException] 交由上层（Media3 LoadErrorHandlingPolicy）决定是否重试。
 */
internal class SmbPrefetchBuffer(
    private val chunkSize: Int = DEFAULT_CHUNK_SIZE,
    private val maxQueuedChunks: Int = DEFAULT_MAX_QUEUED_CHUNKS,
    private val pollTimeoutMs: Long = DEFAULT_POLL_TIMEOUT_MS,
) {
    companion object {
        const val DEFAULT_CHUNK_SIZE = 1 * 1024 * 1024
        const val DEFAULT_MAX_QUEUED_CHUNKS = 4
        const val DEFAULT_POLL_TIMEOUT_MS = 10_000L
        const val RESULT_END_OF_INPUT = -1

        private val EOF_SENTINEL = ByteArray(0)
    }

    private class ChunkEnvelope(
        val bytes: ByteArray?,
        val failure: IOException? = null,
        val isTerminal: Boolean = false,
    )

    private val chunkQueue = LinkedBlockingQueue<ChunkEnvelope>(maxQueuedChunks)
    @Volatile private var cancelled = false
    @Volatile private var generation = 0
    private var thread: Thread? = null

    @Volatile private var failure: IOException? = null

    private var bytesRemaining: Long = 0
    private var pendingChunk: ByteArray? = null
    private var pendingOffset = 0

    fun start(totalBytes: Long, reader: (ByteArray, Int, Int) -> Int) {
        cancel()
        chunkQueue.clear()
        pendingChunk = null
        pendingOffset = 0
        failure = null
        bytesRemaining = totalBytes
        cancelled = false
        val gen = ++generation

        thread = Thread({
            var remaining = totalBytes
            val buf = ByteArray(chunkSize)
            var failureCause: IOException? = null
            try {
                while (!cancelled && generation == gen && remaining > 0) {
                    val toRead = min(chunkSize.toLong(), remaining).toInt()
                    var filled = 0
                    while (filled < toRead && !cancelled && generation == gen) {
                        val n = try {
                            reader(buf, filled, toRead - filled)
                        } catch (e: Exception) {
                            throw SmbDataSourceOpenFailurePolicy.asStreamIOException(
                                "SMB read failed after ${totalBytes - remaining + filled} bytes",
                                e,
                            )
                        }
                        if (n == -1) break
                        if (n == 0) {
                            Thread.sleep(10)
                            continue
                        }
                        filled += n
                    }
                    if (cancelled || generation != gen) break
                    if (filled == 0) {
                        if (remaining > 0L) {
                            failureCause = IOException("Unexpected EOF during SMB read: remaining=$remaining")
                        }
                        break
                    }
                    val envelope = ChunkEnvelope(buf.copyOf(filled))
                    while (!cancelled && generation == gen) {
                        if (chunkQueue.offer(envelope, 100, TimeUnit.MILLISECONDS)) break
                    }
                    remaining -= filled
                }
            } catch (_: InterruptedException) {
                // 正常取消
            } catch (e: Exception) {
                failureCause = e as? IOException ?: IOException("SMB prefetch failed", e)
            }

            if (!cancelled && generation == gen) {
                failure = failureCause
                val terminal = if (failureCause != null) {
                    ChunkEnvelope(null, failure = failureCause, isTerminal = true)
                } else {
                    ChunkEnvelope(EOF_SENTINEL, isTerminal = true)
                }
                offerTerminal(terminal, gen)
            }
        }, "smb-prefetch").apply {
            isDaemon = true
            start()
        }
    }

    private fun offerTerminal(terminal: ChunkEnvelope, gen: Int) {
        val deadline = System.currentTimeMillis() + 5_000L
        while (!cancelled && generation == gen) {
            val leftMs = deadline - System.currentTimeMillis()
            if (leftMs <= 0L) {
                chunkQueue.poll()
                if (chunkQueue.offer(terminal)) return
                continue
            }
            try {
                if (chunkQueue.offer(terminal, min(200L, leftMs), TimeUnit.MILLISECONDS)) return
            } catch (_: InterruptedException) {
                return
            }
        }
    }

    fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        if (length == 0) return 0
        if (bytesRemaining == 0L) return RESULT_END_OF_INPUT

        while (pendingChunk == null || pendingOffset >= pendingChunk!!.size) {
            pendingChunk = null
            val next = try {
                chunkQueue.poll(pollTimeoutMs, TimeUnit.MILLISECONDS)
            } catch (_: InterruptedException) {
                Thread.currentThread().interrupt()
                throw IOException("Interrupted while reading SMB stream")
            }

            if (next == null) {
                // 队列超时未收到块：预读线程退出、报错或网络读取卡死，抛错交由上层重试，绝不假报 EOF。
                failure?.let { throw it }
                val t = thread
                if (t == null || !t.isAlive) {
                    throw IOException("SMB prefetch thread exited unexpectedly before stream end")
                }
                throw IOException("SMB prefetch stalled for ${pollTimeoutMs}ms (no data from server)")
            }

            if (next.isTerminal) {
                next.failure?.let { throw it }
                failure?.let { throw it }
                if (bytesRemaining == 0L) return RESULT_END_OF_INPUT
                throw IOException("Unexpected premature SMB end-of-stream: $bytesRemaining bytes remaining")
            }
            val bytes = next.bytes
            if (bytes == null || bytes.isEmpty()) continue
            pendingChunk = bytes
            pendingOffset = 0
        }

        val chunk = pendingChunk!!
        val available = chunk.size - pendingOffset
        val toCopy = min(min(available.toLong(), bytesRemaining), length.toLong()).toInt()
        System.arraycopy(chunk, pendingOffset, buffer, offset, toCopy)
        pendingOffset += toCopy
        bytesRemaining -= toCopy
        return toCopy
    }

    fun cancel() {
        cancelled = true
        generation++
        thread?.interrupt()
        thread?.join(500)
        thread = null
        chunkQueue.clear()
        pendingChunk = null
        pendingOffset = 0
        failure = null
        bytesRemaining = 0
    }
}
