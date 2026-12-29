package com.github.libretube.util

import com.grack.nanojson.JsonWriter
import org.schabi.newpipe.extractor.downloader.Request
import org.schabi.newpipe.extractor.downloader.Response
import org.schabi.newpipe.extractor.exceptions.ParsingException
import org.schabi.newpipe.extractor.localization.ContentCountry
import org.schabi.newpipe.extractor.services.youtube.YoutubeParsingHelper
import org.schabi.newpipe.extractor.services.youtube.YoutubeStreamHelper
import org.schabi.newpipe.extractor.utils.JsonUtils

/**
 * NewPipe comprueba VISIONOS antes de consultar las demás fuentes. Ante el error genérico
 * de disponibilidad, consulta una vez el reproductor Android de NewPipe. Este usa otra ruta
 * (reel_item_watch), por lo que no vuelve a entrar en el respaldo.
 */
internal fun Response.withPlayerFallback(request: Request): Response {
    if (responseCode() != 200 || request.httpMethod() != "POST" ||
        !request.url().startsWith(YoutubeParsingHelper.YOUTUBEI_V1_GAPIS_URL + "player?") ||
        latestUrl() != request.url() || "UNPLAYABLE" !in responseBody()
    ) return this
    val hasCredentials = request.headers().keys.any {
        it.equals("Authorization", ignoreCase = true) || it.equals("Cookie", ignoreCase = true)
    }
    if (hasCredentials) return this

    val localization = request.localization() ?: return this
    val body = request.dataToSend() ?: return this
    val input = try {
        val status = JsonUtils.toJsonObject(responseBody()).getObject("playabilityStatus")
        if (status.getString("status") != "UNPLAYABLE" ||
            status.getString("reason")?.trim()?.removeSuffix(".") != "This video is not available"
        ) return this
        JsonUtils.toJsonObject(body.decodeToString())
    } catch (_: ParsingException) {
        return this
    }

    val context = input.getObject("context")
    val client = context.getObject("client")
    val user = context.getObject("user")
    if (client.getString("clientName") != "VISIONOS" ||
        user.getBoolean("lockedSafetyMode") || user.getBoolean("enableSafetyMode")
    ) return this

    val country = client.getString("gl")?.takeIf { it.isNotBlank() } ?: return this
    val videoId = input.getString("videoId")?.takeIf { it.isNotBlank() } ?: return this
    val cpn = input.getString("cpn")?.takeIf { it.isNotBlank() } ?: return this
    val alternative = try {
        YoutubeStreamHelper.getAndroidReelPlayerResponse(
            ContentCountry(country), localization, videoId, cpn
        )
    } catch (_: ParsingException) {
        return this
    }
    val details = alternative.getObject("videoDetails")
    val streams = alternative.getObject("streamingData")
    if (alternative.getObject("playabilityStatus").getString("status") != "OK" ||
        details.getString("videoId") != videoId || details.getBoolean("isPrivate") ||
        (streams.getArray("formats").isEmpty() && streams.getArray("adaptiveFormats").isEmpty() &&
            streams.getString("hlsManifestUrl").isNullOrBlank())
    ) return this

    return Response(
        responseCode(), responseMessage(), mapOf("Content-Type" to listOf("application/json")),
        JsonWriter.string(alternative), latestUrl()
    )
}
