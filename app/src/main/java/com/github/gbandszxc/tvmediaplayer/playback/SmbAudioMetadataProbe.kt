package com.github.gbandszxc.tvmediaplayer.playback

import android.net.Uri
import android.util.LruCache
import com.github.gbandszxc.tvmediaplayer.domain.model.SmbConfig
import java.io.File
import java.io.FileOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.util.concurrent.ConcurrentHashMap
import jcifs.smb.SmbFile
import jcifs.smb.SmbFileInputStream
import kotlinx.coroutines.CompletableDeferred
import org.jaudiotagger.audio.AudioFileIO
import org.jaudiotagger.tag.FieldKey

data class SmbAudioMetadata(
    val title: String?,
    val artist: String?,
    val album: String?,
    val lyrics: String?,
    val artworkData: ByteArray?,
)

object SmbAudioMetadataProbe {
    private const val MP4_TAG_PROBE_BYTES = 8L * 1024 * 1024
    private const val MP4_MOOV_MAX_BYTES = 32L * 1024 * 1024
    private const val MP4_CONTAINER_HEADER_MAX_BYTES = 1024L * 1024
    private val MP4_SUFFIXES = setOf("m4a", "mp4", "m4b", "aac", "alac")
    private val MP4_TOP_LEVEL_BOX_TYPES = setOf(
        "ftyp", "styp", "free", "skip", "wide", "moov", "mdat", "moof", "sidx",
    )
    private const val OGG_TAG_PROBE_BYTES = 2L * 1024 * 1024
    private const val FLAC_MAX_METADATA_BYTES = 32L * 1024 * 1024
    private const val FLAC_POST_METADATA_AUDIO_BYTES = 16L * 1024
    private const val MEMORY_CACHE_MAX_KB = 16 * 1024
    private const val MISSING_CACHE_MAX = 2048

    /**
     * 元数据内存缓存按字节预算淘汰（内嵌封面可达数 MB，无上限缓存会在
     * 连续播放/滚动宫格时耗尽 TV 端堆内存）。单位 KB。
     */
    private val memoryCache = object : LruCache<String, SmbAudioMetadata>(MEMORY_CACHE_MAX_KB) {
        override fun sizeOf(key: String, value: SmbAudioMetadata): Int =
            (1024 + (value.artworkData?.size ?: 0)) / 1024
    }
    private val missingKeys = ConcurrentHashMap.newKeySet<String>()
    private val inFlight = ConcurrentHashMap<String, CompletableDeferred<SmbAudioMetadata?>>()
    private val missingArtworkKeys = ConcurrentHashMap.newKeySet<String>()
    private val artworkInFlight = ConcurrentHashMap<String, CompletableDeferred<ByteArray?>>()

    suspend fun probe(config: SmbConfig, mediaUri: String): SmbAudioMetadata? {
        val isSmb = mediaUri.startsWith("smb://", ignoreCase = true)
        val isLocal = Uri.parse(mediaUri).scheme.equals("file", ignoreCase = true)
        if (!isSmb && !isLocal) return null
        val key = if (isSmb) buildKey(config, mediaUri) else mediaUri.trim()
        memoryCache.get(key)?.let { return it }
        if (key in missingKeys) return null

        val waiter = CompletableDeferred<SmbAudioMetadata?>()
        val existing = inFlight.putIfAbsent(key, waiter)
        if (existing != null) return existing.await()

        return try {
            val loaded = if (isSmb) load(config, mediaUri) else loadLocal(mediaUri)
            if (loaded != null) {
                memoryCache.put(key, loaded)
            } else {
                markMissing(missingKeys, key)
            }
            waiter.complete(loaded)
            loaded
        } catch (t: Throwable) {
            waiter.completeExceptionally(t)
            throw t
        } finally {
            inFlight.remove(key, waiter)
        }
    }

    /** 供宫格批量加载使用：只读取格式标签区域，绝不回退为整首 SMB 音频复制。 */
    suspend fun probeArtwork(config: SmbConfig, mediaUri: String): ByteArray? {
        val isSmb = mediaUri.startsWith("smb://", ignoreCase = true)
        val isLocal = Uri.parse(mediaUri).scheme.equals("file", ignoreCase = true)
        if (!isSmb && !isLocal) return null
        val baseKey = if (isSmb) buildKey(config, mediaUri) else mediaUri.trim()
        val key = "$baseKey|artwork"
        if (key in missingArtworkKeys) return null
        // 播放页 probe() 已缓存的完整元数据含内嵌封面，直接复用，避免重复 SMB 探测
        memoryCache.get(baseKey)?.artworkData?.let { return it }
        memoryCache.get(key)?.artworkData?.let { return it }

        val waiter = CompletableDeferred<ByteArray?>()
        val existing = artworkInFlight.putIfAbsent(key, waiter)
        if (existing != null) return existing.await()

        return try {
            val loaded = if (isSmb) {
                load(config, mediaUri, allowFullFallback = false)
            } else {
                loadLocal(mediaUri)
            }
            val artwork = loaded?.artworkData
            if (artwork == null) {
                markMissing(missingArtworkKeys, key)
            } else {
                memoryCache.put(key, SmbAudioMetadata(null, null, null, null, artwork))
            }
            waiter.complete(artwork)
            artwork
        } catch (t: Throwable) {
            waiter.completeExceptionally(t)
            throw t
        } finally {
            artworkInFlight.remove(key, waiter)
        }
    }

    /** miss 集合封顶：超限整体清空，代价只是极端规模下重新探测一次 */
    private fun markMissing(set: MutableSet<String>, key: String) {
        if (set.size >= MISSING_CACHE_MAX) set.clear()
        set += key
    }

    private fun buildKey(config: SmbConfig, mediaUri: String): String {
        return listOf(
            mediaUri.trim(),
            config.host.trim(),
            config.share.trim(),
            config.username.trim(),
            config.guest.toString(),
            config.smb1Enabled.toString(),
        ).joinToString("|")
    }

    private fun load(
        config: SmbConfig,
        mediaUri: String,
        allowFullFallback: Boolean = true,
    ): SmbAudioMetadata? {
        val smbFile = SmbFile(mediaUri, SmbContextFactory.build(config))
        val ext = mediaUri.substringAfterLast('.', "").lowercase()
        val suffix = if (ext.isBlank() || ext.length > 8) "tmp" else ext
        val temp = File.createTempFile("probe-", ".${metadataParserSuffix(suffix)}")
        return try {
            val fastUsed = copySmbForMetadataProbe(
                smbFile,
                temp,
                suffix,
                fastPath = true,
                strictPartial = !allowFullFallback,
            )
            var metadata = extractMetadata(temp)
            if (metadata == null && fastUsed && allowFullFallback) {
                copySmbForMetadataProbe(smbFile, temp, suffix, fastPath = false)
                metadata = extractMetadata(temp)
            }
            metadata
        } finally {
            temp.delete()
        }
    }

    private fun loadLocal(mediaUri: String): SmbAudioMetadata? {
        val file = Uri.parse(mediaUri).path?.let(::File) ?: return null
        return file.takeIf(File::isFile)?.let(::extractMetadata)
    }

    internal fun metadataParserSuffix(sourceSuffix: String): String {
        return if (sourceSuffix == "wave") "wav" else sourceSuffix
    }

    internal fun extractMetadataFromFile(file: File): SmbAudioMetadata? = extractMetadata(file)

    internal fun isMp4Suffix(suffix: String): Boolean = suffix.lowercase() in MP4_SUFFIXES

    private fun extractMetadata(temp: File): SmbAudioMetadata? {
        // MP4/M4A 先走轻量 ilst 解析：jaudiotagger 读取 fragmented MP4 的音轨信息会抛 NPE，
        // 导致封面与内嵌歌词一并丢失；解析不到时再回退 jaudiotagger 兼容特殊封装。
        if (isMp4Suffix(temp.extension)) {
            Mp4TagExtractor.read(temp)?.takeUnless { it.isEmpty }?.let { tags ->
                return SmbAudioMetadata(
                    title = tags.title,
                    artist = tags.artist,
                    album = tags.album,
                    lyrics = tags.lyrics,
                    artworkData = tags.artworkData,
                )
            }
        }
        val tag = runCatching { AudioFileIO.read(temp).tag }.getOrNull() ?: return null
        val title = tag.getFirst(FieldKey.TITLE).trim().ifBlank { null }
        val artist = tag.getFirst(FieldKey.ARTIST).trim().ifBlank { null }
        val album = tag.getFirst(FieldKey.ALBUM).trim().ifBlank { null }
        val lyrics = tag.getFirst(FieldKey.LYRICS).trim().ifBlank { null }
        val artwork = runCatching { tag.firstArtwork?.binaryData }.getOrNull()
        if (title == null && artist == null && album == null && lyrics == null && artwork == null) {
            return null
        }
        return SmbAudioMetadata(
            title = title,
            artist = artist,
            album = album,
            lyrics = lyrics,
            artworkData = artwork,
        )
    }

    private fun copySmbForMetadataProbe(
        smbFile: SmbFile,
        temp: File,
        suffix: String,
        fastPath: Boolean,
        strictPartial: Boolean = false,
    ): Boolean {
        SmbFileInputStream(smbFile).use { input ->
            FileOutputStream(temp, false).use { output ->
                if (!fastPath) {
                    input.copyTo(output)
                    return false
                }
                return copyFastMetadataProbe(input, output, suffix, strictPartial)
            }
        }
    }

    internal fun copyFastMetadataProbe(
        input: InputStream,
        output: OutputStream,
        suffix: String,
        strictPartial: Boolean = false,
    ): Boolean {
        return when (suffix) {
            "mp3" -> {
                copyId3TagRegion(input, output, strictPartial)
                true
            }

            "flac" -> copyFlacMetadataRegion(input, output, strictPartial)

            "wav", "wave" -> WavMetadataProbeCopier.copy(input, output, strictPartial)

            "m4a", "mp4", "m4b", "aac", "alac" -> copyMp4MetadataRegion(input, output)

            "ogg", "opus" -> {
                copyLimited(input, output, OGG_TAG_PROBE_BYTES)
                true
            }

            else -> {
                if (strictPartial) true else {
                    input.copyTo(output)
                    false
                }
            }
        }
    }

    /**
     * MP4/M4A 快速探测：只复制元数据所在的 moov 盒（以及很小的 ftyp/styp 容器头），
     * 通过 skip 跳过 mdat/moof 等音频数据。
     * moov 可能位于文件头（faststart / fragmented MP4）或文件尾；SMB 流的 skip
     * 仅移动读取指针而不产生网络传输，因此无需为了读取标签整首下载音频。
     */
    internal fun copyMp4MetadataRegion(input: InputStream, output: OutputStream): Boolean {
        val firstHeader = readMp4BoxHeader(input) ?: return true
        if (firstHeader.type !in MP4_TOP_LEVEL_BOX_TYPES) {
            // 非 MP4 容器（例如裸 ADTS AAC），沿用有界头部复制
            output.write(firstHeader.rawHeader)
            val remaining = MP4_TAG_PROBE_BYTES - firstHeader.rawHeader.size
            if (remaining > 0) copyLimited(input, output, remaining)
            return true
        }
        var header: Mp4BoxHeader? = firstHeader
        while (header != null) {
            val box = header
            if (box.size == 0L) {
                if (box.type == "moov") {
                    output.write(box.rawHeader)
                    copyLimited(input, output, MP4_MOOV_MAX_BYTES)
                }
                return true
            }
            val payloadBytes = box.size - box.rawHeader.size
            if (payloadBytes < 0) return true
            when (box.type) {
                "moov" -> {
                    output.write(box.rawHeader)
                    copyExactly(input, output, minOf(payloadBytes, MP4_MOOV_MAX_BYTES))
                    return true
                }

                "ftyp", "styp" -> {
                    if (box.size <= MP4_CONTAINER_HEADER_MAX_BYTES) {
                        output.write(box.rawHeader)
                        copyExactly(input, output, payloadBytes)
                    } else if (!skipFully(input, payloadBytes)) {
                        return true
                    }
                }

                else -> if (!skipFully(input, payloadBytes)) return true
            }
            header = readMp4BoxHeader(input)
        }
        return true
    }

    private class Mp4BoxHeader(
        val type: String,
        val size: Long,
        val rawHeader: ByteArray,
    )

    private fun readMp4BoxHeader(input: InputStream): Mp4BoxHeader? {
        val head = ByteArray(8)
        if (input.readFully(head) < 8) return null
        val size32 = readUInt32(head, 0)
        val type = fourCc(head, 4)
        if (size32 == 1L) {
            val ext = ByteArray(8)
            if (input.readFully(ext) < 8) return null
            val largeSize = readUInt64(ext, 0)
            if (largeSize < 16) return null
            return Mp4BoxHeader(type, largeSize, head + ext)
        }
        if (size32 == 0L) return Mp4BoxHeader(type, 0L, head)
        if (size32 < 8) return null
        return Mp4BoxHeader(type, size32, head)
    }

    private fun readUInt32(bytes: ByteArray, offset: Int): Long =
        ((bytes[offset].toLong() and 0xFF) shl 24) or
            ((bytes[offset + 1].toLong() and 0xFF) shl 16) or
            ((bytes[offset + 2].toLong() and 0xFF) shl 8) or
            (bytes[offset + 3].toLong() and 0xFF)

    private fun readUInt64(bytes: ByteArray, offset: Int): Long =
        (readUInt32(bytes, offset) shl 32) or readUInt32(bytes, offset + 4)

    private fun fourCc(bytes: ByteArray, offset: Int): String =
        String(bytes, offset, 4, Charsets.ISO_8859_1)

    private fun skipFully(input: InputStream, bytes: Long): Boolean {
        var remaining = bytes
        val discard = ByteArray(8192)
        while (remaining > 0) {
            val skipped = runCatching { input.skip(remaining) }.getOrDefault(0L)
            if (skipped > 0) {
                remaining -= skipped
                continue
            }
            val read = input.read(discard, 0, minOf(discard.size.toLong(), remaining).toInt())
            if (read <= 0) return false
            remaining -= read
        }
        return true
    }

    private fun copyFlacMetadataRegion(
        input: InputStream,
        output: OutputStream,
        strictPartial: Boolean,
    ): Boolean {
        val signature = ByteArray(4)
        val signatureRead = input.readFully(signature)
        output.write(signature, 0, signatureRead)
        if (signatureRead < 4) {
            if (!strictPartial) input.copyTo(output)
            return strictPartial
        }
        if (
            signature[0] != 'f'.code.toByte() ||
            signature[1] != 'L'.code.toByte() ||
            signature[2] != 'a'.code.toByte() ||
            signature[3] != 'C'.code.toByte()
        ) {
            if (!strictPartial) input.copyTo(output)
            return strictPartial
        }

        var copiedMetadataBytes = 0L
        var isLastBlock = false
        val blockHeader = ByteArray(4)
        while (!isLastBlock) {
            val headerRead = input.readFully(blockHeader)
            if (headerRead < 4) return true
            output.write(blockHeader)

            isLastBlock = (blockHeader[0].toInt() and 0x80) != 0
            val blockLength =
                ((blockHeader[1].toInt() and 0xFF) shl 16) or
                    ((blockHeader[2].toInt() and 0xFF) shl 8) or
                    (blockHeader[3].toInt() and 0xFF)

            if (blockLength > 0) {
                copyExactly(input, output, blockLength.toLong())
                copiedMetadataBytes += blockLength.toLong()
                if (copiedMetadataBytes >= FLAC_MAX_METADATA_BYTES) break
            }
        }

        copyLimited(input, output, FLAC_POST_METADATA_AUDIO_BYTES)
        return true
    }

    private fun copyExactly(input: InputStream, output: OutputStream, bytes: Long) {
        var remaining = bytes
        val buffer = ByteArray(8192)
        while (remaining > 0) {
            val n = input.read(buffer, 0, minOf(buffer.size.toLong(), remaining).toInt())
            if (n <= 0) break
            output.write(buffer, 0, n)
            remaining -= n
        }
    }

    private fun copyLimited(input: InputStream, output: OutputStream, bytes: Long) {
        copyExactly(input, output, bytes)
    }

    private fun InputStream.readFully(buffer: ByteArray): Int {
        var total = 0
        while (total < buffer.size) {
            val n = read(buffer, total, buffer.size - total)
            if (n <= 0) break
            total += n
        }
        return total
    }

    private fun copyId3TagRegion(input: InputStream, output: OutputStream, strictPartial: Boolean) {
        val header = ByteArray(10)
        var totalRead = 0
        while (totalRead < 10) {
            val n = input.read(header, totalRead, 10 - totalRead)
            if (n < 0) break
            totalRead += n
        }
        output.write(header, 0, totalRead)
        if (totalRead < 10) {
            if (!strictPartial) input.copyTo(output)
            return
        }
        if (header[0] != 0x49.toByte() || header[1] != 0x44.toByte() || header[2] != 0x33.toByte()) {
            if (!strictPartial) input.copyTo(output)
            return
        }
        val tagContentSize =
            ((header[6].toInt() and 0x7F) shl 21) or
                ((header[7].toInt() and 0x7F) shl 14) or
                ((header[8].toInt() and 0x7F) shl 7) or
                (header[9].toInt() and 0x7F)
        var remaining = tagContentSize.toLong()
        val buf = ByteArray(8192)
        while (remaining > 0) {
            val n = input.read(buf, 0, minOf(buf.size.toLong(), remaining).toInt())
            if (n < 0) break
            output.write(buf, 0, n)
            remaining -= n
        }
        val audioBuf = ByteArray(65536)
        val audioRead = input.read(audioBuf)
        if (audioRead > 0) output.write(audioBuf, 0, audioRead)
    }
}
