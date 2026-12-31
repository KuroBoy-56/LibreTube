package com.github.libretube.helpers

import android.os.Handler
import android.os.Looper
import androidx.media3.common.Player
import com.github.libretube.api.obj.Streams

/**
 * Las formas de reproducir un video, en orden de intento. Si una falla o se queda trabada, el
 * reproductor pasa a la siguiente desde el mismo segundo, como en la app de Roku.
 *
 * HLS es el del cliente visionOS (`getHlsUrl()` del extractor): no necesita PO token ni descifrar
 * firmas, por eso es el respaldo más estable.
 */
object StreamFallback {
    enum class Kind { SABR, HLS, DASH, MP4 }

    // Tras un fallo de SABR, los videos siguientes empiezan por HLS durante un rato.
    private const val PREFER_HLS_MS = 30 * 60 * 1000L

    @Volatile
    private var sabrFailedAt = 0L

    fun kinds(streams: Streams): List<Kind> {
        val kinds = buildList {
            if (streams.isOnDemand && !streams.serverAbrStreamingUrl.isNullOrBlank() &&
                !streams.videoPlaybackUstreamerConfig.isNullOrBlank()
            ) {
                add(Kind.SABR)
            }
            if (!streams.hls.isNullOrBlank()) add(Kind.HLS)
            val hasDash = if (!streams.isOnDemand) {
                // En un directo recién terminado solo es seguro usar un manifiesto ya publicado.
                !streams.dash.isNullOrBlank()
            } else {
                // "sabr://..." no se puede reproducir por DASH.
                streams.videoStreams.any { it.url?.startsWith("sabr://") != true }
            }
            if (hasDash) add(Kind.DASH)
            // Último recurso para videos grabados, sin mezclar el MP4 con las pistas DASH.
            if (!streams.isLive && !streams.muxedMp4Url.isNullOrBlank()) add(Kind.MP4)
        }
        val preferHls = System.currentTimeMillis() - sabrFailedAt < PREFER_HLS_MS
        return if (preferHls) kinds.sortedBy { it != Kind.HLS } else kinds
    }

    fun failed(kind: Kind) {
        if (kind == Kind.SABR) sabrFailedAt = System.currentTimeMillis()
    }

    /** Llama a [onStall] si el video lleva [timeoutMs] cargando sin bajar nada (trabado, no lento). */
    class StallWatcher(
        private val player: Player,
        private val timeoutMs: Long = 15_000L,
        private val onStall: () -> Unit
    ) : Player.Listener {
        private val handler = Handler(Looper.getMainLooper())
        private var lastBuffered = 0L
        private val check = object : Runnable {
            override fun run() {
                if (player.playbackState != Player.STATE_BUFFERING) return
                val buffered = player.bufferedPosition
                if (!player.playWhenReady || buffered > lastBuffered) {
                    lastBuffered = buffered
                    handler.postDelayed(this, timeoutMs)
                } else {
                    onStall()
                }
            }
        }

        override fun onPlaybackStateChanged(playbackState: Int) {
            handler.removeCallbacks(check)
            if (playbackState == Player.STATE_BUFFERING) {
                lastBuffered = player.bufferedPosition
                handler.postDelayed(check, timeoutMs)
            }
        }

        fun stop() = handler.removeCallbacks(check)
    }
}
