package com.github.gbandszxc.tvmediaplayer.playback

import androidx.media3.common.ParserException
import androidx.media3.common.PlaybackException
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.FileNotFoundException
import java.io.IOException
import java.net.ConnectException
import java.net.SocketException
import java.net.SocketTimeoutException
import java.net.UnknownHostException

@RunWith(RobolectricTestRunner::class)
class SmbRetryableErrorPolicyTest {

    @Test
    fun networkAndTransportErrorsAreRetryable() {
        assertTrue(SmbRetryableErrorPolicy.isRetryable(SocketTimeoutException("Read timed out")))
        assertTrue(SmbRetryableErrorPolicy.isRetryable(UnknownHostException("nas.local")))
        assertTrue(SmbRetryableErrorPolicy.isRetryable(ConnectException("Connection refused")))
        assertTrue(SmbRetryableErrorPolicy.isRetryable(SocketException("Connection reset")))
        assertTrue(
            SmbRetryableErrorPolicy.isRetryable(
                IOException("Failed to open SMB stream", ConnectException("refused"))
            )
        )
        assertTrue(
            SmbRetryableErrorPolicy.isRetryable(
                IOException("SMB prefetch stalled for 10000ms (no data from server)")
            )
        )
    }

    @Test
    fun missingFileAuthAndParserErrorsAreNotRetryable() {
        assertFalse(SmbRetryableErrorPolicy.isRetryable(FileNotFoundException("missing.flac")))
        assertFalse(
            SmbRetryableErrorPolicy.isRetryable(
                SmbDataSourceOpenFailurePolicy.wrapOpenFailure("smb://nas/a.flac", FileNotFoundException())
            )
        )
        assertFalse(SmbRetryableErrorPolicy.isRetryable(IOException("Logon failure: unknown user name or bad password.")))
        assertFalse(SmbRetryableErrorPolicy.isRetryable(IOException("STATUS_ACCESS_DENIED")))
        assertFalse(SmbRetryableErrorPolicy.isRetryable(ParserException.createForMalformedContainer("unexpected frame", null)))

        val wrappedInPlayback = PlaybackException(
            "io",
            IOException("open failed", FileNotFoundException("gone")),
            PlaybackException.ERROR_CODE_IO_UNSPECIFIED,
        )
        assertFalse(SmbRetryableErrorPolicy.isRetryablePlaybackError(wrappedInPlayback))

        val networkPlayback = PlaybackException(
            "io",
            SocketTimeoutException("timeout"),
            PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT,
        )
        assertTrue(SmbRetryableErrorPolicy.isRetryablePlaybackError(networkPlayback))
    }
}
