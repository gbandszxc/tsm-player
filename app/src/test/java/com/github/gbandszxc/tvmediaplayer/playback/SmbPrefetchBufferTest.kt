package com.github.gbandszxc.tvmediaplayer.playback

import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.SocketTimeoutException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class SmbPrefetchBufferTest {

    @Test
    fun normalStreamReadsAllBytesAndThenReturnsEndOfInput() {
        val source = ByteArray(10_000) { (it % 127).toByte() }
        var pos = 0
        val buffer = SmbPrefetchBuffer(chunkSize = 1024, maxQueuedChunks = 2, pollTimeoutMs = 500)
        try {
            buffer.start(source.size.toLong()) { out, off, len ->
                if (pos >= source.size) return@start -1
                val n = minOf(len, source.size - pos)
                System.arraycopy(source, pos, out, off, n)
                pos += n
                n
            }
            val received = ByteArrayOutputStream()
            val tmp = ByteArray(700)
            while (true) {
                val n = buffer.read(tmp, 0, tmp.size)
                if (n == SmbPrefetchBuffer.RESULT_END_OF_INPUT) break
                received.write(tmp, 0, n)
            }
            assertEquals(source.size, received.size())
            assertTrue(source.contentEquals(received.toByteArray()))
        } finally {
            buffer.cancel()
        }
    }

    @Test
    fun midStreamExceptionIsThrownNotReportedAsEof() {
        val source = ByteArray(2048) { 1 }
        var pos = 0
        var reads = 0
        val buffer = SmbPrefetchBuffer(chunkSize = 512, maxQueuedChunks = 4, pollTimeoutMs = 500)
        try {
            buffer.start(8192L) { out, off, len ->
                reads++
                if (reads <= 2) {
                    System.arraycopy(source, pos % source.size, out, off, minOf(len, source.size - (pos % source.size)))
                    pos += len
                    return@start len
                }
                throw SocketTimeoutException("router rebooted")
            }
            val out = ByteArray(512)
            var gotError = false
            try {
                for (i in 0 until 20) buffer.read(out, 0, out.size)
            } catch (e: IOException) {
                gotError = true
                assertTrue(e.cause is SocketTimeoutException || e.causeChain().any { it is SocketTimeoutException })
            }
            assertTrue("Expected IOException instead of silent EOF, reads=$reads", gotError)
        } finally {
            buffer.cancel()
        }
    }

    @Test
    fun prematureMinusOneWithoutDeclaredBytesIsTreatedAsError() {
        val buffer = SmbPrefetchBuffer(chunkSize = 512, maxQueuedChunks = 4, pollTimeoutMs = 500)
        try {
            var given = false
            buffer.start(4096L) { out, off, len ->
                if (given) return@start -1
                given = true
                out.fill(3, off, off + len)
                len
            }
            val out = ByteArray(1024)
            var threw = false
            try {
                for (i in 0 until 20) {
                    val n = buffer.read(out, 0, out.size)
                    if (n == SmbPrefetchBuffer.RESULT_END_OF_INPUT) break
                }
            } catch (_: IOException) {
                threw = true
            }
            assertTrue("Premature -1 must throw IOException, not return RESULT_END_OF_INPUT", threw)
        } finally {
            buffer.cancel()
        }
    }

    @Test
    fun stalledPrefetchTimesOutWithIOExceptionInsteadOfEof() {
        val buffer = SmbPrefetchBuffer(chunkSize = 512, maxQueuedChunks = 2, pollTimeoutMs = 150)
        try {
            buffer.start(4096L) { _, _, len ->
                Thread.sleep(5_000)
                len
            }
            val out = ByteArray(512)
            try {
                buffer.read(out, 0, out.size)
                fail("Should throw on stalled read")
            } catch (e: IOException) {
                assertTrue(e.message.orEmpty().contains("stalled") || e.message.orEmpty().contains("exited"))
            }
        } finally {
            buffer.cancel()
        }
    }

    @Test
    fun restartAfterFailureReadsFreshStreamCleanly() {
        val buffer = SmbPrefetchBuffer(chunkSize = 512, maxQueuedChunks = 2, pollTimeoutMs = 500)
        try {
            buffer.start(1024L) { _, _, _ -> throw IOException("network down") }
            val out = ByteArray(512)
            var firstFailed = false
            try {
                repeat(4) { buffer.read(out, 0, out.size) }
            } catch (_: IOException) {
                firstFailed = true
            }
            assertTrue(firstFailed)

            var offset = 0
            buffer.start(1024L) { dst, off, len ->
                val n = minOf(len, 1024 - offset)
                if (n <= 0) return@start -1
                dst.fill(7, off, off + n)
                offset += n
                n
            }
            var total = 0
            while (true) {
                val n = buffer.read(out, 0, out.size)
                if (n == SmbPrefetchBuffer.RESULT_END_OF_INPUT) break
                assertEquals(7.toByte(), out[0])
                total += n
            }
            assertEquals(1024, total)
        } finally {
            buffer.cancel()
        }
    }

    private fun Throwable.causeChain(): Sequence<Throwable> = sequence {
        var c: Throwable? = this@causeChain
        while (c != null) {
            yield(c)
            c = c.cause
        }
    }
}
