package com.speakaloud.app.speech

import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.text.SimpleDateFormat
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import kotlin.math.roundToInt

internal class EdgeSpeech(
    private val client: OkHttpClient, private val sockets: WebSocket.Factory = client,
) {
    @Volatile private var skewSeconds = 0L

    fun voices(session: SpeechSession): List<VoiceChoice> {
        repeat(2) { attempt ->
            session.check()
            val call = client.newCall(headers("$HTTPS/voices/list?trustedclienttoken=${EdgeToken.TRUSTED_CLIENT}&${token()}")
                .header("Accept", "*/*")
                .header("Sec-Fetch-Site", "none")
                .header("Sec-Fetch-Mode", "cors")
                .header("Sec-Fetch-Dest", "empty").build())
            session.call = call
            try {
                if (session.cancelled.get()) call.cancel()
                session.check()
                call.execute().use { response ->
                    if (response.code == 403 && attempt == 0 && adjustClock(response)) return@repeat
                    check(response.isSuccessful) { "Edge voice list unavailable: HTTP ${response.code}" }
                    val body = checkNotNull(response.body)
                    val source = body.source()
                    source.request(4_000_001)
                    check(source.buffer.size <= 4_000_000) { "Edge voice list too large" }
                    val voices = JSONArray(source.buffer.readUtf8())
                    return (0 until voices.length()).map { i ->
                        val v = voices.getJSONObject(i)
                        VoiceChoice(v.getString("Name"),
                            "${v.optString("FriendlyName", v.getString("ShortName"))} · ${v.getString("Locale")}",
                            "edge", languageTag = v.getString("Locale"),
                            gender = VoiceGender.fromCatalog(v.optString("Gender")))
                    }.sortedBy { it.label }
                }
            } finally {
                session.call = null
            }
        }
        error("Edge voice list unavailable")
    }

    fun synthesize(
        chunk: SpeechChunk, voice: VoiceChoice, speed: Float, output: File, session: SpeechSession,
        onRetry: (String) -> Unit = {},
    ): List<SpeechMark> {
        require(voice.id.startsWith("Microsoft Server Speech Text to Speech Voice (") && voice.id.endsWith(")")) {
            "Invalid Edge voice; reload voices"
        }
        var clockAdjusted = false
        repeat(4) { attempt ->
            val failure = AtomicReference<Throwable>()
            val retryDate = AtomicReference<String>()
            val complete = CountDownLatch(1)
            val lock = Any()
            var finished = false
            var audioBytes = 0L
            var cursor = 0
            val marks = mutableListOf<SpeechMark>()
            fun fail(error: Throwable) {
                failure.compareAndSet(null, error)
                finished = true
                complete.countDown()
            }
            fun fail(message: String) = fail(IllegalStateException(message))
            val request = headers("$WSS/edge/v1?TrustedClientToken=${EdgeToken.TRUSTED_CLIENT}" +
                "&ConnectionId=${uuid()}&${token()}")
                .header("Origin", "chrome-extension://jdiccldimpdaibmpdkjnbmckianbfold")
                .header("Pragma", "no-cache")
                .header("Cache-Control", "no-cache").build()
            session.check()
            val stream = FileOutputStream(output)
            val socket = try { sockets.newWebSocket(request, object : WebSocketListener() {
                override fun onOpen(webSocket: WebSocket, response: Response) {
                    if (session.cancelled.get()) { webSocket.cancel(); return }
                    val timestamp = timestamp()
                    val config = """{"context":{"synthesis":{"audio":{"metadataoptions":{"sentenceBoundaryEnabled":"false","wordBoundaryEnabled":"true"},"outputFormat":"audio-24khz-48kbitrate-mono-mp3"}}}}"""
                    val rate = ((speed - 1f) * 100).roundToInt()
                    val rateString = if (rate >= 0) "+$rate%" else "$rate%"
                    val ssml = "<speak version='1.0' xmlns='http://www.w3.org/2001/10/synthesis' xml:lang='en-US'>" +
                        "<voice name='${SpeechText.xml(voice.id)}'><prosody pitch='+0Hz' rate='$rateString' volume='+0%'>" +
                        "${SpeechText.xml(chunk.text)}</prosody></voice></speak>"
                    val configured = webSocket.send("X-Timestamp:$timestamp\r\nContent-Type:application/json; charset=utf-8\r\n" +
                        "Path:speech.config\r\n\r\n$config\r\n")
                    val sent = configured && webSocket.send("X-RequestId:${uuid()}\r\nContent-Type:application/ssml+xml\r\n" +
                        "X-Timestamp:${timestamp}Z\r\nPath:ssml\r\n\r\n$ssml")
                    if (!sent) {
                        synchronized(lock) { fail(ConnectionFailure("Edge connection interrupted before sending audio", true)) }
                        webSocket.cancel()
                    }
                }

                override fun onMessage(webSocket: WebSocket, text: String) {
                    synchronized(lock) {
                        if (finished || session.cancelled.get()) return
                        try {
                            val split = text.indexOf("\r\n\r\n")
                            check(split >= 0) { "Malformed Edge response" }
                            when (path(text.substring(0, split))) {
                                "audio.metadata" -> {
                                    val metadata = JSONObject(text.substring(split + 4)).getJSONArray("Metadata")
                                    for (i in 0 until metadata.length()) {
                                        val item = metadata.getJSONObject(i)
                                        if (item.getString("Type") != "WordBoundary") continue
                                        val data = item.getJSONObject("Data")
                                        val word = unescape(data.getJSONObject("text").getString("Text"))
                                        val start = chunk.text.indexOf(word, cursor, ignoreCase = true)
                                        if (word.isNotEmpty() && start >= 0) {
                                            val end = start + word.length
                                            marks += SpeechMark(data.getLong("Offset") / 10_000,
                                                chunk.start + start, chunk.start + end)
                                            cursor = end
                                        }
                                    }
                                }
                                "turn.end" -> {
                                    if (audioBytes == 0L) fail("Edge returned no audio for this voice/text")
                                    else { finished = true; complete.countDown() }
                                    webSocket.close(1000, null)
                                }
                                "turn.start", "response" -> Unit
                                else -> fail("Unexpected Edge speech response")
                            }
                        } catch (_: Exception) {
                            fail("Invalid Edge speech metadata")
                            webSocket.cancel()
                        }
                    }
                }

                override fun onMessage(webSocket: WebSocket, bytes: ByteString) {
                    synchronized(lock) {
                        if (finished || session.cancelled.get()) return
                        try {
                            check(bytes.size >= 2)
                            val headerSize = ((bytes[0].toInt() and 255) shl 8) or (bytes[1].toInt() and 255)
                            check(headerSize + 2 <= bytes.size)
                            val header = bytes.substring(2, 2 + headerSize).utf8()
                            check(path(header) == "audio")
                            val data = bytes.substring(2 + headerSize)
                            if (data.size != 0) {
                                check(header.lineSequence().any { it.trim().equals("Content-Type:audio/mpeg", true) })
                                audioBytes += data.size
                                check(audioBytes <= 20_000_000) { "Edge audio response too large" }
                                stream.write(data.toByteArray())
                            }
                        } catch (_: Exception) {
                            fail("Invalid Edge audio response")
                            webSocket.cancel()
                        }
                    }
                }

                override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                    try {
                        synchronized(lock) {
                            if (finished) return
                            if (response?.code == 403) retryDate.set(response.header("Date"))
                            val certificateFailure = t is javax.net.ssl.SSLPeerUnverifiedException ||
                                t is javax.net.ssl.SSLHandshakeException && t.cause is java.security.cert.CertificateException
                            val transient = response?.code in listOf(408, 429, 500, 502, 503, 504) ||
                                response == null && t is IOException && !certificateFailure
                            fail(ConnectionFailure("Edge connection failed${response?.let { ": HTTP ${it.code}" }
                                ?: if (certificateFailure) "; secure connection could not be verified" else "; check your network"}",
                                transient, t))
                        }
                    } finally { response?.close() }
                }

                override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
                    synchronized(lock) {
                        if (!finished) fail(ConnectionFailure(
                            "Edge connection closed before complete audio was received", code !in listOf(1003, 1008)))
                    }
                    webSocket.close(1000, null)
                }

                override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                    synchronized(lock) {
                        if (!finished) fail(ConnectionFailure(
                            "Edge connection closed before complete audio was received", code !in listOf(1003, 1008)))
                    }
                }
            }) } catch (e: Throwable) {
                stream.close()
                throw e
            }
            session.socket = socket
            if (session.cancelled.get()) socket.cancel()
            var succeeded = false
            var retryDelay = 0L
            try {
                try {
                    waitFor(complete, session, 90, "Edge speech timed out")
                } catch (error: IllegalStateException) {
                    if (error.message != "Edge speech timed out") throw error
                    throw ConnectionFailure("Edge speech timed out", true, error)
                }
                failure.get()?.let { throw it }
                synchronized(lock) { stream.flush() }
                succeeded = true
                return synchronized(lock) { marks.sortedBy { it.millis } }
            } catch (error: ConnectionFailure) {
                session.check()
                val corrected = !clockAdjusted && retryDate.get()?.let(::adjustClock) == true
                if (corrected) clockAdjusted = true
                if (!corrected && !error.retryable) throw error
                if (attempt == 3) throw IOException(
                    "Edge could not reconnect. Check your internet connection and press Read to resume.", error)
                retryDelay = if (corrected) 0 else 1000L shl attempt
            } finally {
                synchronized(lock) { finished = true; stream.close() }
                socket.cancel()
                session.socket = null
                if (!succeeded) output.delete()
            }
            session.check()
            onRetry("Reconnecting selected Edge voice… (${attempt + 1}/3)")
            val deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(retryDelay)
            while (System.nanoTime() < deadline) {
                session.check()
                Thread.sleep(40)
            }
        }
        error("Edge rejected the speech request; reload voices and retry")
    }

    private fun token() = "Sec-MS-GEC=${EdgeToken.generate(System.currentTimeMillis() / 1000 + skewSeconds)}" +
        "&Sec-MS-GEC-Version=${EdgeToken.VERSION}"

    private fun adjustClock(response: Response) = response.header("Date")?.let(::adjustClock) ?: false
    private fun adjustClock(date: String): Boolean = try {
        skewSeconds = ZonedDateTime.parse(date, DateTimeFormatter.RFC_1123_DATE_TIME).toEpochSecond() -
            System.currentTimeMillis() / 1000
        true
    } catch (_: Exception) { false }

    private fun headers(url: String) = Request.Builder().url(url)
        .header("User-Agent", "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 " +
            "(KHTML, like Gecko) Chrome/143.0.0.0 Safari/537.36 Edg/143.0.0.0")
        .header("Accept-Language", "en-US,en;q=0.9")
        .header("Cookie", "muid=${uuid().uppercase(Locale.ROOT)};")

    companion object {
        private class ConnectionFailure(message: String, val retryable: Boolean, cause: Throwable? = null) :
            IOException(message, cause)
        private const val HTTPS = "https://speech.platform.bing.com/consumer/speech/synthesize/readaloud"
        private const val WSS = "wss://speech.platform.bing.com/consumer/speech/synthesize/readaloud"
        private fun uuid() = UUID.randomUUID().toString().replace("-", "")
        private fun timestamp() = SimpleDateFormat(
            "EEE MMM dd yyyy HH:mm:ss 'GMT+0000 (Coordinated Universal Time)'", Locale.US,
        ).apply { timeZone = TimeZone.getTimeZone("UTC") }.format(Date())
        private fun path(header: String): String? = header.split("\r\n").firstOrNull {
            it.substringBefore(':').equals("Path", true)
        }?.substringAfter(':')?.trim()
        private fun unescape(text: String) = text.replace("&lt;", "<").replace("&gt;", ">")
            .replace("&quot;", "\"").replace("&apos;", "'").replace("&amp;", "&")
    }
}
