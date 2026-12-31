package com.github.libretube.helpers

import android.content.Context
import androidx.annotation.OptIn
import androidx.core.net.toUri
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.exoplayer.dash.DashMediaSource
import androidx.media3.exoplayer.hls.HlsMediaSource
import androidx.media3.exoplayer.source.MediaSource
import androidx.media3.exoplayer.source.ProgressiveMediaSource
import com.github.libretube.api.obj.Streams
import com.github.libretube.player.SabrMediaSource
import com.github.libretube.player.manifest.SabrManifest
import com.github.libretube.util.YoutubeHlsPlaylistParser

/**
 * La fuente de un Short con la forma [kind] (el orden de intento lo da [StreamFallback.kinds],
 * igual que en el reproductor principal).
 */
object ShortsMediaSources {
    @OptIn(UnstableApi::class)
    fun create(context: Context, videoId: String, streams: Streams, kind: StreamFallback.Kind): MediaSource {
        val dataSourceFactory = DefaultDataSource.Factory(context)
        return when (kind) {
            StreamFallback.Kind.SABR -> {
                val mediaItem = MediaItem.Builder()
                    .setUri(streams.serverAbrStreamingUrl!!.toUri())
                    .setMimeType("application/vnd.yt-ump")
                    .build()
                SabrMediaSource.Factory(SabrManifest(videoId, streams)).createMediaSource(mediaItem)
            }

            StreamFallback.Kind.DASH -> {
                val dashUri = if (!streams.isOnDemand) {
                    requireNotNull(streams.dash).toUri()
                } else {
                    PlayerHelper.createDashSource(
                        streams.copy(videoStreams = streams.videoStreams.filter {
                            it.url?.startsWith("sabr://") != true
                        }),
                        context
                    )
                }
                val mediaItem = MediaItem.Builder()
                    .setUri(dashUri)
                    .setMimeType(MimeTypes.APPLICATION_MPD)
                    .build()
                DashMediaSource.Factory(dataSourceFactory).createMediaSource(mediaItem)
            }

            // HLS del cliente visionOS: no necesita PO token.
            StreamFallback.Kind.HLS -> {
                val mediaItem = MediaItem.Builder()
                    .setUri(streams.hls!!.toUri())
                    .setMimeType(MimeTypes.APPLICATION_M3U8)
                    .build()
                HlsMediaSource.Factory(dataSourceFactory)
                    .setPlaylistParserFactory(YoutubeHlsPlaylistParser.Factory())
                    .createMediaSource(mediaItem)
            }

            StreamFallback.Kind.MP4 -> {
                val mediaItem = MediaItem.Builder()
                    .setUri(requireNotNull(streams.muxedMp4Url).toUri())
                    .setMimeType(MimeTypes.VIDEO_MP4)
                    .build()
                ProgressiveMediaSource.Factory(dataSourceFactory).createMediaSource(mediaItem)
            }
        }
    }
}
