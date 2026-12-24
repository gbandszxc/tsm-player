package com.github.gbandszxc.tvmediaplayer.playback

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream

class Mp4TagExtractorTest {

    private val jpegBytes = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xE0.toByte(), 0x00, 0x10, 0x4A, 0x46, 0x49, 0x46)
    private val lyricsText = "[00:07.66]前辈\n[148:55.87]多听几次被治愈"
    private val titleText = "イチャラブ2人暮らし～あなたのことが大好きな後輩ちゃん～"
    private val artistText = "春花らん"

    @Test
    fun `reads title artist lyrics and artwork from fragmented mp4 moov`() {
        val file = fragmentedMp4(moovAtEnd = false)
        val tags = Mp4TagExtractor.read(file)
        assertNotNull(tags)
        assertEquals(titleText, tags!!.title)
        assertEquals(artistText, tags.artist)
        assertNull(tags.album)
        assertEquals(lyricsText, tags.lyrics)
        assertArrayEquals(jpegBytes, tags.artworkData)
    }

    @Test
    fun `reads album and falls back to album artist when artist is missing`() {
        val ilst = atom(
            "ilst",
            item("aART", textData("合辑歌手")) +
                item(ALBUM, textData("测试专辑")),
        )
        val file = tempFile("aart", mp4(moovWithIlst(ilst)))
        val tags = Mp4TagExtractor.read(file)
        assertNotNull(tags)
        assertEquals("合辑歌手", tags!!.artist)
        assertEquals("测试专辑", tags.album)
        assertNull(tags.title)
    }

    @Test
    fun `fast probe copies only moov and skips fragmented media payload`() {
        val source = buildFragmentedMp4(moovAtEnd = false)
        val input = CountingInputStream(ByteArrayInputStream(source))
        val output = ByteArrayOutputStream()

        assertTrue(SmbAudioMetadataProbe.copyFastMetadataProbe(input, output, "m4a"))
        assertTrue("probe output must stay small, was ${output.size()}", output.size() < 8 * 1024)
        assertTrue("probe must not read mdat bytes, read ${input.bytesRead}", input.bytesRead < 8 * 1024)

        val temp = tempFile("probe-fragmented", output.toByteArray())
        val metadata = SmbAudioMetadataProbe.extractMetadataFromFile(temp)
        assertNotNull(metadata)
        assertEquals(titleText, metadata!!.title)
        assertEquals(artistText, metadata.artist)
        assertEquals(lyricsText, metadata.lyrics)
        assertArrayEquals(jpegBytes, metadata.artworkData)
    }

    @Test
    fun `fast probe finds moov after large 32-bit mdat`() {
        val source = buildFragmentedMp4(moovAtEnd = true, useLargeMdatSize = false)
        val input = CountingInputStream(ByteArrayInputStream(source))
        val output = ByteArrayOutputStream()

        assertTrue(SmbAudioMetadataProbe.copyFastMetadataProbe(input, output, "m4a"))
        assertTrue("probe output must stay small, was ${output.size()}", output.size() < 8 * 1024)
        assertTrue("mdat must be skipped instead of read, read ${input.bytesRead}", input.bytesRead < 8 * 1024)

        val metadata = SmbAudioMetadataProbe.extractMetadataFromFile(tempFile("probe-tail", output.toByteArray()))
        assertNotNull(metadata)
        assertEquals(titleText, metadata!!.title)
        assertArrayEquals(jpegBytes, metadata.artworkData)
    }

    @Test
    fun `fast probe skips 64-bit mdat box sizes`() {
        val source = buildFragmentedMp4(moovAtEnd = true, useLargeMdatSize = true)
        val input = CountingInputStream(ByteArrayInputStream(source))
        val output = ByteArrayOutputStream()

        assertTrue(SmbAudioMetadataProbe.copyFastMetadataProbe(input, output, "m4a"))
        assertTrue("probe output must stay small, was ${output.size()}", output.size() < 8 * 1024)
        assertTrue("mdat must be skipped instead of read, read ${input.bytesRead}", input.bytesRead < 8 * 1024)

        val metadata = SmbAudioMetadataProbe.extractMetadataFromFile(tempFile("probe-large", output.toByteArray()))
        assertNotNull(metadata)
        assertEquals(lyricsText, metadata!!.lyrics)
    }

    @Test
    fun `non mp4 container keeps bounded head copy behavior`() {
        val source = ByteArray(64 * 1024) { 0x11 }
        val output = ByteArrayOutputStream()
        assertTrue(SmbAudioMetadataProbe.copyFastMetadataProbe(ByteArrayInputStream(source), output, "aac"))
        assertArrayEquals(source, output.toByteArray())
    }

    private fun fragmentedMp4(moovAtEnd: Boolean): File =
        tempFile("fragmented", buildFragmentedMp4(moovAtEnd))

    private fun buildFragmentedMp4(moovAtEnd: Boolean, useLargeMdatSize: Boolean = false): ByteArray {
        val ftyp = atom("ftyp", "M4A ".toByteArray() + byteArrayOf(0, 0, 0, 0) + "isomM4A ".toByteArray())
        val moov = mp4(moovWithIlst(fullIlst()))
        val sidx = atom("sidx", ByteArray(32) { 0 })
        val moof = atom("moof", atom("mfhd", ByteArray(8) { 0 }))
        val mediaPayload = ByteArray(512 * 1024) { 0x5A }
        val mdat = if (useLargeMdatSize) {
            val payload = atomPayload("mdat", mediaPayload)
            val header = ByteArray(16)
            writeUInt32(header, 0, 1L)
            "mdat".toByteArray(Charsets.ISO_8859_1).copyInto(header, 4)
            writeUInt64(header, 8, 16L + payload.size)
            header + payload
        } else {
            atom("mdat", mediaPayload)
        }
        return if (moovAtEnd) {
            ftyp + moof + mdat + moov
        } else {
            ftyp + moov + sidx + moof + mdat + moof + mdat
        }
    }

    private fun moovWithIlst(ilst: ByteArray): ByteArray {
        val meta = atom("meta", ByteArray(4) { 0 } + atom("hdlr", ByteArray(24) { 0 }) + ilst)
        val udta = atom("udta", meta)
        return atom("moov", atom("mvhd", ByteArray(100) { 0 }) + udta + atom("mvex", atom("trex", ByteArray(24) { 0 })))
    }

    private fun mp4(moov: ByteArray): ByteArray =
        atom("ftyp", "M4A ".toByteArray() + byteArrayOf(0, 0, 0, 0) + "isomM4A ".toByteArray()) + moov

    private fun fullIlst(): ByteArray = atom(
        "ilst",
        item(COVER, binaryData(jpegBytes, dataType = 13)) +
            item(ARTIST, textData(artistText)) +
            item(LYRICS, textData(lyricsText)) +
            item(TITLE, textData(titleText)),
    )

    private fun item(key: ByteArray, data: ByteArray): ByteArray =
        atomWithTypeBytes(key, data)

    private fun item(key: String, data: ByteArray): ByteArray =
        atom(key, data)

    private fun textData(text: String): ByteArray = binaryData(text.toByteArray(Charsets.UTF_8), dataType = 1)

    private fun binaryData(payload: ByteArray, dataType: Int): ByteArray {
        val body = ByteArray(8 + payload.size)
        writeUInt32(body, 0, dataType.toLong())
        writeUInt32(body, 4, 0L)
        payload.copyInto(body, 8)
        return atom("data", body)
    }

    private fun atom(type: String, payload: ByteArray): ByteArray =
        atomWithTypeBytes(type.toByteArray(Charsets.ISO_8859_1), payload)

    private fun atomWithTypeBytes(type: ByteArray, payload: ByteArray): ByteArray {
        val out = ByteArray(8 + payload.size)
        writeUInt32(out, 0, out.size.toLong())
        type.copyInto(out, 4)
        payload.copyInto(out, 8)
        return out
    }

    private fun atomPayload(type: String, payload: ByteArray): ByteArray {
        val out = atom(type, payload)
        return out.copyOfRange(8, out.size)
    }

    private fun writeUInt32(target: ByteArray, offset: Int, value: Long) {
        target[offset] = (value ushr 24).toByte()
        target[offset + 1] = (value ushr 16).toByte()
        target[offset + 2] = (value ushr 8).toByte()
        target[offset + 3] = value.toByte()
    }

    private fun writeUInt64(target: ByteArray, offset: Int, value: Long) {
        writeUInt32(target, offset, value ushr 32)
        writeUInt32(target, offset + 4, value and 0xFFFFFFFFL)
    }

    private fun tempFile(prefix: String, bytes: ByteArray): File {
        val file = File.createTempFile(prefix, ".m4a")
        file.deleteOnExit()
        file.writeBytes(bytes)
        return file
    }

    private class CountingInputStream(private val delegate: InputStream) : InputStream() {
        var bytesRead: Long = 0L
            private set

        override fun read(): Int {
            val value = delegate.read()
            if (value >= 0) bytesRead++
            return value
        }

        override fun read(b: ByteArray, off: Int, len: Int): Int {
            val count = delegate.read(b, off, len)
            if (count > 0) bytesRead += count
            return count
        }

        override fun skip(n: Long): Long = delegate.skip(n)

        override fun close() = delegate.close()
    }

    private companion object {
        val TITLE = byteArrayOf(0xA9.toByte(), 'n'.code.toByte(), 'a'.code.toByte(), 'm'.code.toByte())
        val ARTIST = byteArrayOf(0xA9.toByte(), 'A'.code.toByte(), 'R'.code.toByte(), 'T'.code.toByte())
        val LYRICS = byteArrayOf(0xA9.toByte(), 'l'.code.toByte(), 'y'.code.toByte(), 'r'.code.toByte())
        const val ALBUM = "\u00A9alb"
        const val COVER = "covr"
    }
}
