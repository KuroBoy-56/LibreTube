package com.github.libretube.util

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.schabi.newpipe.extractor.NewPipe
import org.schabi.newpipe.extractor.downloader.Downloader
import org.schabi.newpipe.extractor.downloader.Request
import org.schabi.newpipe.extractor.downloader.Response
import org.schabi.newpipe.extractor.localization.Localization
import org.schabi.newpipe.extractor.services.youtube.YoutubeParsingHelper

class PlayerResponseFallbackTest {
    private val previous = NewPipe.getDownloader()
    private val locale = NewPipe.getPreferredLocalization()
    private val country = NewPipe.getPreferredContentCountry()
    private val url = YoutubeParsingHelper.YOUTUBEI_V1_GAPIS_URL + "player?id=abcdefghijk"
    private val unavailable =
        """{"playabilityStatus":{"status":"UNPLAYABLE","reason":"This video is not available"}}"""
    private val formats = """[{"itag":18,"url":"https://example.invalid/video.mp4"}]"""
    private val playable = """{"playabilityStatus":{"status":"OK"},"videoDetails":{"videoId":"abcdefghijk"},"streamingData":{"formats":$formats}}"""
    private var alternative = playable
    private var calls = 0

    private fun request(
        client: String = "VISIONOS",
        locked: Boolean = false,
        headers: Map<String, List<String>> = emptyMap()
    ) = Request(
        "POST", url, headers,
        """{"context":{"client":{"clientName":"$client","gl":"PA"},"user":{"lockedSafetyMode":$locked}},"videoId":"abcdefghijk","cpn":"test"}""".encodeToByteArray(),
        Localization.DEFAULT, false
    )

    private fun response(body: String, location: String = url) =
        Response(200, "OK", emptyMap(), body, location)

    @Before
    fun mockPlayer() {
        NewPipe.init(object : Downloader() {
            override fun execute(request: Request): Response {
                calls++
                val body = requireNotNull(request.dataToSend()).decodeToString()
                assertTrue(body.contains("\"gl\":\"PA\""))
                val answer = when {
                    "/visitor_id?" in request.url() ->
                        """{"responseContext":{"visitorData":"local-visitor-id-for-test"}}"""
                    "/reel_item_watch?" in request.url() -> {
                        assertTrue(body.contains("\"videoId\":\"abcdefghijk\""))
                        """{"playerResponse":$alternative}"""
                    }
                    else -> error("Unexpected endpoint")
                }
                return response(answer, request.url()).withPlayerFallback(request)
            }
        })
    }

    @After
    fun restoreDownloader() {
        NewPipe.init(previous, locale, country)
    }

    @Test
    fun genericFailureCanRecoverTheSamePublicVideo() {
        val result = response(unavailable).withPlayerFallback(request())
        assertEquals(playable, result.responseBody())
        assertEquals(2, calls) // Una consulta de visitante y una del reproductor Android.
    }

    @Test
    fun skipsWorkingSourcesAndExplicitRestrictions() {
        for (body in listOf(
            playable,
            unavailable.replace("UNPLAYABLE", "LOGIN_REQUIRED"),
            unavailable.replace("not available", "not available in your country"),
            unavailable.replace("not available", "available to members only")
        )) {
            val original = response(body)
            assertSame(original, original.withPlayerFallback(request()))
        }
        val original = response(unavailable)
        assertSame(original, original.withPlayerFallback(request("IOS")))
        assertSame(original, original.withPlayerFallback(request(locked = true)))
        for (header in listOf("authorization", "Cookie")) {
            val signed = request(headers = mapOf(header to listOf("test")))
            assertSame(original, original.withPlayerFallback(signed))
        }
        assertEquals(0, calls)
    }

    @Test
    fun rejectsWrongPrivateUnavailableAndEmptyResponses() {
        val original = response(unavailable)
        for (bad in listOf(
            playable.replace("abcdefghijk", "klmnopqrstu"),
            playable.replace("\"videoId\"", "\"isPrivate\":true,\"videoId\""),
            unavailable,
            playable.replace(formats, "[]")
        )) {
            alternative = bad
            assertSame(original, original.withPlayerFallback(request()))
        }
        assertEquals(8, calls)
    }
}
