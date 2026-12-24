package com.github.gbandszxc.tvmediaplayer.playback

import java.io.File
import java.io.RandomAccessFile
import java.nio.charset.Charset

/**
 * 轻量 MP4/M4A 标签读取器：直接解析 `moov/udta/meta/ilst` 盒结构。
 *
 * jaudiotagger 3.0.1 的 `Mp4InfoReader` 读取 fragmented MP4（`moov + mvex + sidx + moof/mdat`，
 * 常见于 B 站等工具转码的 m4a）时会因音轨信息不完整抛 NPE，导致整份标签（封面、内嵌歌词、
 * 标题/歌手）读取失败。这里只解析元数据盒，不依赖音轨流信息，也不要求完整音频数据。
 */
object Mp4TagExtractor {
    data class Tags(
        val title: String?,
        val artist: String?,
        val album: String?,
        val lyrics: String?,
        val artworkData: ByteArray?,
    ) {
        val isEmpty: Boolean
            get() = title == null && artist == null && album == null && lyrics == null && artworkData == null
    }

    private const val MAX_TEXT_BYTES = 2 * 1024 * 1024
    private const val MAX_ARTWORK_BYTES = 32 * 1024 * 1024

    private const val TYPE_MOOV = 0x6D6F6F76 // moov
    private const val TYPE_UDTA = 0x75647461 // udta
    private const val TYPE_META = 0x6D657461 // meta
    private const val TYPE_HDLR = 0x68646C72 // hdlr
    private const val TYPE_ILST = 0x696C7374 // ilst
    private const val TYPE_DATA = 0x64617461 // data

    private const val KEY_TITLE = 0xA96E616D.toInt() // ©nam
    private const val KEY_ARTIST = 0xA9415254.toInt() // ©ART
    private const val KEY_ALBUM_ARTIST = 0x61415254 // aART
    private const val KEY_ALBUM = 0xA9616C62.toInt() // ©alb
    private const val KEY_LYRICS = 0xA96C7972.toInt() // ©lyr
    private const val KEY_COVER = 0x636F7672 // covr

    private const val DATA_TYPE_UTF8 = 1
    private const val DATA_TYPE_UTF16_BE = 2

    private class Box(
        val type: Int,
        val payloadStart: Long,
        val end: Long,
    )

    private class MutableTags {
        var title: String? = null
        var artist: String? = null
        var albumArtist: String? = null
        var album: String? = null
        var lyrics: String? = null
        var artworkData: ByteArray? = null

        fun toTags(): Tags? {
            val resolvedArtist = artist ?: albumArtist
            val tags = Tags(
                title = title,
                artist = resolvedArtist,
                album = album,
                lyrics = lyrics,
                artworkData = artworkData,
            )
            return tags.takeUnless { it.isEmpty }
        }
    }

    fun read(file: File): Tags? = runCatching {
        RandomAccessFile(file, "r").use { raf -> read(raf) }
    }.getOrNull()

    internal fun read(raf: RandomAccessFile): Tags? {
        val length = raf.length()
        if (length < 8) return null
        var pos = 0L
        while (pos + 8 <= length) {
            val box = readBox(raf, pos, length) ?: break
            if (box.type == TYPE_MOOV) {
                parseMoov(raf, box)?.let { return it }
            }
            if (box.end <= pos) break
            pos = box.end
        }
        return null
    }

    private fun readBox(raf: RandomAccessFile, pos: Long, limit: Long): Box? {
        if (pos + 8 > limit) return null
        raf.seek(pos)
        val size32 = raf.readInt().toLong() and 0xFFFFFFFFL
        val type = raf.readInt()
        val headerSize: Int
        val size: Long
        when (size32) {
            0L -> {
                headerSize = 8
                size = limit - pos
            }
            1L -> {
                if (pos + 16 > limit) return null
                headerSize = 16
                size = raf.readLong()
            }
            else -> {
                headerSize = 8
                size = size32
            }
        }
        if (size < headerSize) return null
        val end = if (pos + size < pos) limit else minOf(pos + size, limit)
        return Box(type, pos + headerSize, end)
    }

    private inline fun forEachChild(raf: RandomAccessFile, parent: Box, action: (Box) -> Unit) {
        var pos = parent.payloadStart
        while (pos + 8 <= parent.end) {
            val child = readBox(raf, pos, parent.end) ?: break
            action(child)
            if (child.end <= pos) break
            pos = child.end
        }
    }

    private fun parseMoov(raf: RandomAccessFile, moov: Box): Tags? {
        val tags = MutableTags()
        forEachChild(raf, moov) { child ->
            when (child.type) {
                TYPE_UDTA -> parseUdta(raf, child, tags)
                TYPE_META -> parseMeta(raf, child, tags)
            }
        }
        return tags.toTags()
    }

    private fun parseUdta(raf: RandomAccessFile, udta: Box, tags: MutableTags) {
        forEachChild(raf, udta) { child ->
            when (child.type) {
                TYPE_META -> parseMeta(raf, child, tags)
            }
        }
    }

    private fun parseMeta(raf: RandomAccessFile, meta: Box, tags: MutableTags) {
        // 标准 ISO meta 是 FullBox（4 字节 version/flags）；部分封装会省略这 4 字节。
        val start = if (hasMetaVersionFlags(raf, meta)) meta.payloadStart + 4 else meta.payloadStart
        if (start >= meta.end) return
        val content = Box(TYPE_META, start, meta.end)
        forEachChild(raf, content) { child ->
            when (child.type) {
                TYPE_ILST -> parseIlst(raf, child, tags)
            }
        }
    }

    private fun hasMetaVersionFlags(raf: RandomAccessFile, meta: Box): Boolean {
        if (meta.payloadStart + 8 > meta.end) return false
        raf.seek(meta.payloadStart + 4)
        return raf.readInt() != TYPE_HDLR
    }

    private fun parseIlst(raf: RandomAccessFile, ilst: Box, tags: MutableTags) {
        forEachChild(raf, ilst) { item ->
            when (item.type) {
                KEY_TITLE -> if (tags.title == null) tags.title = readText(raf, item)
                KEY_ARTIST -> if (tags.artist == null) tags.artist = readText(raf, item)
                KEY_ALBUM_ARTIST -> if (tags.albumArtist == null) tags.albumArtist = readText(raf, item)
                KEY_ALBUM -> if (tags.album == null) tags.album = readText(raf, item)
                KEY_LYRICS -> if (tags.lyrics == null) tags.lyrics = readText(raf, item)
                KEY_COVER -> if (tags.artworkData == null) tags.artworkData = readArtwork(raf, item)
            }
        }
    }

    private fun readText(raf: RandomAccessFile, item: Box): String? {
        var result: String? = null
        forEachChild(raf, item) { child ->
            if (result == null && child.type == TYPE_DATA) {
                result = readTextData(raf, child)
            }
        }
        return result
    }

    private fun readTextData(raf: RandomAccessFile, data: Box): String? {
        val payloadLength = data.end - data.payloadStart
        if (payloadLength <= 8) return null
        raf.seek(data.payloadStart)
        val dataType = raf.readInt()
        raf.readInt() // locale
        val byteCount = minOf(payloadLength - 8, MAX_TEXT_BYTES.toLong()).toInt()
        val bytes = ByteArray(byteCount)
        raf.readFully(bytes)
        val charset = when (dataType) {
            DATA_TYPE_UTF16_BE -> Charsets.UTF_16BE
            DATA_TYPE_UTF8 -> Charsets.UTF_8
            else -> Charset.forName("UTF-8")
        }
        return bytes.toString(charset)
            .trim('\u0000', ' ', '\t', '\r', '\n')
            .ifBlank { null }
    }

    private fun readArtwork(raf: RandomAccessFile, item: Box): ByteArray? {
        var result: ByteArray? = null
        forEachChild(raf, item) { child ->
            if (result == null && child.type == TYPE_DATA) {
                result = readArtworkData(raf, child)
            }
        }
        return result
    }

    private fun readArtworkData(raf: RandomAccessFile, data: Box): ByteArray? {
        val payloadLength = data.end - data.payloadStart
        if (payloadLength <= 8) return null
        raf.seek(data.payloadStart)
        raf.readInt() // data type: 13 = JPEG, 14 = PNG, 0 = binary
        raf.readInt() // locale
        val byteCount = payloadLength - 8
        if (byteCount > MAX_ARTWORK_BYTES) return null
        val bytes = ByteArray(byteCount.toInt())
        raf.readFully(bytes)
        return bytes.takeIf { it.isNotEmpty() }
    }
}
