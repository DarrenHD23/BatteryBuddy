package com.example.fiskertemp

import java.net.HttpURLConnection
import java.net.URL

/** Sends the event log straight to the developer's log receiver (server/log-receiver), once the user has allowed it. Empty URL = not set up: the email way is used. */
object LogUpload {
    const val URL = "https://bb-log-sender.darrenhd.workers.dev/log"
    const val KEY = "kj54;234j2;34kj2134;jkadsfasdf"          // the same value as the Worker's APP_KEY
    val ready get() = URL.isNotEmpty() && KEY.isNotEmpty()

    /** Blocking: call from a thread. Returns null when sent, else a short reason. */
    fun send(text: String, install: String, ver: String, car: String): String? {
        return try {
            val c = URL(URL).openConnection() as HttpURLConnection
            c.requestMethod = "POST"; c.connectTimeout = 12000; c.readTimeout = 20000; c.doOutput = true
            c.setRequestProperty("Content-Type", "text/plain; charset=utf-8")
            c.setRequestProperty("X-BB-Key", KEY); c.setRequestProperty("X-BB-Install", install); c.setRequestProperty("X-BB-Ver", ver)
            c.setRequestProperty("X-BB-Car", java.net.URLEncoder.encode(car, "UTF-8"))
            val bos = java.io.ByteArrayOutputStream()
            java.util.zip.GZIPOutputStream(bos).use { it.write(text.toByteArray(Charsets.UTF_8)) }
            val b = bos.toByteArray()
            c.setRequestProperty("X-BB-Gzip", "1")
            c.setFixedLengthStreamingMode(b.size)
            c.outputStream.use { it.write(b) }
            val code = c.responseCode
            c.disconnect()
            when (code) { 200 -> null; 429 -> "already sent a moment ago, try again in a minute"; 413 -> "the log is too large"; else -> "the receiver answered $code" }
        } catch (e: Exception) { "no connection (${e.message?.take(60) ?: e.javaClass.simpleName})" }
    }
}
