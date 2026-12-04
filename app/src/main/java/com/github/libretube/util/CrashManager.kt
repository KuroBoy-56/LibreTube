package com.github.libretube.util

import android.os.Build
import android.util.Log
import org.json.JSONObject
import java.io.File
import java.io.OutputStreamWriter
import java.net.HttpURLConnection
import java.net.URL
import kotlin.system.exitProcess

class CrashManager(
    private val appVersion: String,
    private val apiUrl: String,
    private val appName: String,
    private val pendingFile: File
) : Thread.UncaughtExceptionHandler {
    // Guardamos el manejador que LibreTube usa por defecto
    private val defaultHandler = Thread.getDefaultUncaughtExceptionHandler()

    override fun uncaughtException(thread: Thread, exception: Throwable) {
        try {
            val json = buildReport("FATAL_CRASH", exception, thread.name)
            // Primero al disco: si el envío no alcanza antes de que el proceso muera, sale en el próximo arranque.
            runCatching { pendingFile.writeText(json) }
            // Nunca en el hilo del fallo: si es el principal, Android prohíbe la red ahí
            // (NetworkOnMainThreadException) y el reporte se perdía sin decir nada.
            val sender = Thread {
                if (post(json)) runCatching { pendingFile.delete() }
            }
            sender.start()
            sender.join(SEND_WAIT_MS)
        } catch (_: Throwable) {
        }

        // Llamamos al manejador original para que la app cierre correctamente
        defaultHandler?.uncaughtException(thread, exception) ?: exitProcess(1)
    }

    private fun buildReport(tipo: String, exception: Throwable, threadName: String): String =
        JSONObject().apply {
            put("app_name", appName)
            put("tipo", tipo)
            put("mensaje", "${exception.javaClass.simpleName}: ${exception.message ?: "Sin mensaje"}")
            put("stacktrace", "Hilo: $threadName\n" + exception.stackTraceToString())
            put("dispositivo", "${Build.MANUFACTURER} ${Build.MODEL} (Android ${Build.VERSION.RELEASE})")
            put("version_app", appVersion)
        }.toString()

    /** true si el panel lo recibió (2xx). */
    private fun post(json: String): Boolean {
        if (apiUrl.isEmpty()) return false
        return try {
            val conn = URL(apiUrl).openConnection() as HttpURLConnection
            conn.requestMethod = "POST"
            conn.setRequestProperty("Content-Type", "application/json")
            conn.doOutput = true
            conn.connectTimeout = 3000
            conn.readTimeout = 3000
            OutputStreamWriter(conn.outputStream).use { it.write(json) }
            val ok = conn.responseCode in 200..299
            conn.disconnect()
            ok
        } catch (e: Exception) {
            Log.e("CrashManager", "Fallo al enviar error al servidor: ${e.message}")
            false
        }
    }

    /** Reenvía el cierre que no alcanzó a salir la vez anterior. */
    private fun sendPending() {
        val json = runCatching { pendingFile.takeIf { it.exists() }?.readText() }.getOrNull() ?: return
        if (post(json)) runCatching { pendingFile.delete() }
    }

    companion object {
        private const val SEND_WAIT_MS = 4000L
        private var instance: CrashManager? = null

        fun init(appVersion: String, apiUrl: String, appName: String, filesDir: File) {
            val manager = CrashManager(appVersion, apiUrl, appName, File(filesDir, "pending_crash.json"))
            instance = manager
            Thread.setDefaultUncaughtExceptionHandler(manager)
            Thread { manager.sendPending() }.start()
        }

        /** Error atrapado (la app sigue abierta): se avisa al panel en segundo plano. */
        fun report(tipo: String, exception: Throwable) {
            val manager = instance ?: return
            Thread {
                runCatching { manager.post(manager.buildReport(tipo, exception, Thread.currentThread().name)) }
            }.start()
        }
    }
}
