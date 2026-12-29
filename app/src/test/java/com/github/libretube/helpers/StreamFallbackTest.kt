package com.github.libretube.helpers

import com.github.libretube.api.findMuxedMp4Url
import com.github.libretube.api.obj.PipedStream
import com.github.libretube.api.obj.Streams
import com.github.libretube.helpers.StreamFallback.Kind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.schabi.newpipe.extractor.MediaFormat
import org.schabi.newpipe.extractor.stream.DeliveryMethod
import org.schabi.newpipe.extractor.stream.VideoStream

class StreamFallbackTest {
    private val mp4 = "https://example.invalid/video.mp4?itag=18"

    private fun video(
        url: String = mp4,
        videoOnly: Boolean = false,
        method: DeliveryMethod = DeliveryMethod.PROGRESSIVE_HTTP,
        format: MediaFormat = MediaFormat.MPEG_4
    ) = VideoStream.Builder()
        .setId("18")
        .setContent(url, true)
        .setMediaFormat(format)
        .setIsVideoOnly(videoOnly)
        .setDeliveryMethod(method)
        .setResolution("360p")
        .build()

    private fun vod() = Streams(
        title = "Video",
        description = "",
        uploader = "",
        uploaderUrl = null,
        thumbnailUrl = "",
        category = "Education",
        uploaderVerified = false,
        duration = 145,
        muxedMp4Url = listOf(video()).findMuxedMp4Url()
    )

    @Test
    fun sabrWithNoHlsOrSeparateUrlsKeepsTheCombinedMp4() {
        val streams = vod().copy(
            serverAbrStreamingUrl = "https://example.invalid/sabr",
            videoPlaybackUstreamerConfig = "AQ==",
            videoStreams = listOf(PipedStream(url = "sabr://134", videoOnly = true)),
            audioStreams = listOf(PipedStream(url = "sabr://140", videoOnly = false))
        )
        assertEquals(listOf(Kind.SABR, Kind.MP4), StreamFallback.kinds(streams))
        val noConfig = streams.copy(videoPlaybackUstreamerConfig = null)
        assertEquals(listOf(Kind.MP4), StreamFallback.kinds(noConfig))
        val emptyConfig = streams.copy(videoPlaybackUstreamerConfig = "")
        assertEquals(listOf(Kind.MP4), StreamFallback.kinds(emptyConfig))
        assertEquals(listOf(Kind.MP4), StreamFallback.kinds(vod()))
    }

    @Test
    fun mp4IsLastAndOnlyUsedForRecordedVideos() {
        val streams = vod().copy(
            hls = "https://example.invalid/video.m3u8",
            videoStreams = listOf(PipedStream(url = "https://example.invalid/video", videoOnly = true))
        )
        assertEquals(listOf(Kind.HLS, Kind.DASH, Kind.MP4), StreamFallback.kinds(streams))
        assertEquals(listOf(Kind.HLS, Kind.DASH), StreamFallback.kinds(streams.copy(muxedMp4Url = null)))
        assertEquals(listOf(Kind.HLS), StreamFallback.kinds(streams.copy(livestream = true)))
    }

    @Test
    fun ignoresIncompatibleSourcesAndKeepsTheOriginalHttpsUrl() {
        val incompatible = listOf(
            video(url = "sabr://18"),
            video(url = "http://example.invalid/video"),
            video(url = "https://"),
            video(videoOnly = true),
            video(method = DeliveryMethod.DASH),
            video(format = MediaFormat.WEBM)
        )
        assertNull(incompatible.findMuxedMp4Url())
        assertEquals(mp4, (incompatible + video()).findMuxedMp4Url())
    }
}
