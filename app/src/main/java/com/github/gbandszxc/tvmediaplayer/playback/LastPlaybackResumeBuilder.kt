package com.github.gbandszxc.tvmediaplayer.playback

import android.net.Uri
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.Player
import com.github.gbandszxc.tvmediaplayer.data.repo.isAudioFile
import com.github.gbandszxc.tvmediaplayer.domain.model.SmbConfig

data class LastPlaybackResumeRequest(
    val mediaItems: List<MediaItem>,
    val startIndex: Int,
    val positionMs: Long,
    val playWhenReady: Boolean
) {
    fun start(player: Player, config: SmbConfig) {
        PlaybackConfigStore.update(config)
        player.repeatMode = Player.REPEAT_MODE_OFF
        player.shuffleModeEnabled = false
        player.setMediaItems(mediaItems, startIndex, positionMs.coerceAtLeast(0))
        player.prepare()
        if (playWhenReady) player.play()
    }
}

object LastPlaybackResumeBuilder {
    fun forAutoResume(snapshot: LastPlaybackStore.Snapshot): LastPlaybackResumeRequest? {
        if (snapshot.currentIndex !in snapshot.queueUris.indices) return null
        // 队列会连续播放，不能只检查首曲。限制到浏览器支持的两种来源和音频扩展名。
        for (raw in snapshot.queueUris) {
            val uri = Uri.parse(raw)
            if (!isAudioFile(uri.lastPathSegment.orEmpty())) return null
            when (uri.scheme) {
                "file" -> if (!uri.path.orEmpty().startsWith('/')) return null
                "smb" -> {
                    val host = snapshot.sourceConfig?.host?.trim() ?: return null
                    if (host.isBlank() || !uri.authority.equals(host, ignoreCase = true)) return null
                }
                else -> return null
            }
        }
        return fromSnapshot(snapshot)
    }

    fun fromSnapshot(snapshot: LastPlaybackStore.Snapshot): LastPlaybackResumeRequest? {
        if (snapshot.queueUris.isEmpty()) return null
        val startIndex = snapshot.currentIndex.coerceIn(0, snapshot.queueUris.lastIndex)
        val mediaItems = snapshot.queueUris.mapIndexed { index, uri ->
            val mediaId = snapshot.queueMediaIds.getOrElse(index) { "" }
            val title = if (index == startIndex) {
                snapshot.title.ifBlank { PlaybackMetadataFallbacks.titleFromMediaId(mediaId) }
            } else {
                PlaybackMetadataFallbacks.titleFromMediaId(mediaId)
            }
            val artist = if (index == startIndex) {
                snapshot.artist.ifBlank { PlaybackMetadataFallbacks.artistFromConfig(snapshot.sourceConfig) }
            } else {
                PlaybackMetadataFallbacks.artistFromConfig(snapshot.sourceConfig)
            }
            val albumTitle = if (index == startIndex) {
                snapshot.albumTitle.ifBlank { PlaybackMetadataFallbacks.albumFromMediaId(snapshot.sourceConfig, mediaId) }
            } else {
                PlaybackMetadataFallbacks.albumFromMediaId(snapshot.sourceConfig, mediaId)
            }
            MediaItem.Builder()
                .setUri(uri)
                .setMediaId(mediaId)
                .setMediaMetadata(
                    MediaMetadata.Builder()
                        .setTitle(title.ifBlank { null })
                        .setArtist(artist?.ifBlank { null })
                        .setAlbumTitle(albumTitle?.ifBlank { null })
                        .build()
                )
                .build()
        }
        return LastPlaybackResumeRequest(
            mediaItems = mediaItems,
            startIndex = startIndex,
            positionMs = snapshot.positionMs,
            playWhenReady = true
        )
    }
}
