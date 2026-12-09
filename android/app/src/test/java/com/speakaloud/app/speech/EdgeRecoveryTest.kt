package com.speakaloud.app.speech

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import okhttp3.*
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import okio.ByteString
import org.junit.After
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.io.IOException
import java.util.concurrent.CancellationException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], manifest = Config.NONE)
class EdgeRecoveryTest {
    private val client = OkHttpClient()
    private val directory = File(ApplicationProvider.getApplicationContext<Context>().cacheDir,
        "edge-recovery").apply { mkdirs() }
    private val output = File(directory, "speech.mp3")
    private val voice = VoiceChoice("Microsoft Server Speech Text to Speech Voice (en-US, AndrewNeural)",
        "Andrew", "edge")

    @After fun cleanup() {
        directory.deleteRecursively()
        client.dispatcher.executorService.shutdown()
        client.connectionPool.evictAll()
    }

    @Test fun interruptedAudioRetriesFromScratchWithoutDuplicateAudioOrWordMarks() {
        val retries = mutableListOf<String>()
        val factory = Factory { attempt, socket, listener ->
            listener.onOpen(socket, response(socket.request(), 101))
            metadata(listener, socket, if (attempt == 1) 9_000_000 else 0)
            audio(listener, socket, if (attempt == 1) "partial" else "complete")
            if (attempt == 1) listener.onFailure(socket, IOException("Connection reset"), null)
            else listener.onMessage(socket, "Path:turn.end\r\n\r\n")
        }
        val marks = EdgeSpeech(client, factory).synthesize(SpeechChunk("Hello.", 40), voice,
            1f, output, SpeechSession(), retries::add)
        assertEquals(2, factory.attempts)
        assertEquals("complete", output.readText())
        assertEquals(listOf(SpeechMark(0, 40, 45)), marks)
        assertEquals(1, retries.size)
        assertTrue(factory.sockets.all { it.cancelled })
        assertTrue(factory.sockets.all { it.messages.last().contains(voice.id) })
    }

    @Test(timeout = 5000) fun closingBeforeTurnEndReconnectsWithoutWaitingForNinetySecondTimeout() {
        val factory = Factory { attempt, socket, listener ->
            if (attempt == 1) listener.onClosing(socket, 1001, "Going away")
            else {
                audio(listener, socket, "complete")
                listener.onMessage(socket, "Path:turn.end\r\n\r\n")
            }
        }
        EdgeSpeech(client, factory).synthesize(SpeechChunk("Hello.", 0), voice, 1f, output, SpeechSession())
        assertEquals(2, factory.attempts)
        assertEquals("complete", output.readText())
    }

    @Test fun persistentTransientFailuresHaveBoundedRetriesAndLeaveNoPartialFile() {
        val factory = Factory { _, socket, listener ->
            audio(listener, socket, "partial")
            listener.onFailure(socket, IOException("Service unavailable"), response(socket.request(), 503))
        }
        val error = assertThrows(IOException::class.java) {
            EdgeSpeech(client, factory).synthesize(SpeechChunk("Hello.", 0), voice, 1f, output, SpeechSession())
        }
        assertTrue(error.message!!.contains("could not reconnect"))
        assertEquals(4, factory.attempts)
        assertFalse(output.exists())
    }

    @Test fun permanentRejectionDoesNotKeepRetryingOrChangeVoice() {
        val factory = Factory { _, socket, listener ->
            listener.onFailure(socket, IOException("Invalid request"), response(socket.request(), 400))
        }
        val error = assertThrows(IOException::class.java) {
            EdgeSpeech(client, factory).synthesize(SpeechChunk("Hello.", 0), voice, 1f, output, SpeechSession())
        }
        assertTrue(error.message!!.contains("HTTP 400"))
        assertEquals(1, factory.attempts)
        assertFalse(output.exists())
    }

    @Test fun forbiddenHandshakeCorrectsClockAndRetriesWithFreshToken() {
        val factory = Factory { attempt, socket, listener ->
            if (attempt == 1) {
                listener.onFailure(socket, IOException("Clock skew"), response(socket.request(), 403)
                    .newBuilder().header("Date", "Tue, 14 Nov 2023 22:13:20 GMT").build())
            } else {
                assertEquals(
                    "2CD23A2CA0B2595A-F3C846C370E05F9CC83ACC5F995C5F5D87A4D0F14CE8936A0F902E64099E38A2",
                    socket.request().url.queryParameter("Sec-MS-GEC"))
                audio(listener, socket, "complete")
                listener.onMessage(socket, "Path:turn.end\r\n\r\n")
            }
        }
        EdgeSpeech(client, factory).synthesize(SpeechChunk("Hello.", 0), voice, 1f, output, SpeechSession())
        assertEquals(2, factory.attempts)
    }

    @Test fun certificateFailuresAreNotRetriedOrBypassed() {
        val factory = Factory { _, socket, listener ->
            listener.onFailure(socket, javax.net.ssl.SSLPeerUnverifiedException("Certificate mismatch"), null)
        }
        val error = assertThrows(IOException::class.java) {
            EdgeSpeech(client, factory).synthesize(SpeechChunk("Hello.", 0), voice, 1f, output, SpeechSession())
        }
        assertTrue(error.message!!.contains("secure connection"))
        assertEquals(1, factory.attempts)
    }

    @Test fun stopInterruptsReconnectBackoffAndCannotLaunchAnotherAttempt() {
        val retrying = CountDownLatch(1)
        val session = SpeechSession()
        val factory = Factory { _, socket, listener ->
            listener.onFailure(socket, IOException("Disconnected"), null)
        }
        val executor = Executors.newSingleThreadExecutor()
        try {
            val result = executor.submit<Boolean> {
                try {
                    EdgeSpeech(client, factory).synthesize(SpeechChunk("Hello.", 0), voice, 1f, output,
                        session) { retrying.countDown() }
                    false
                } catch (_: CancellationException) { true }
            }
            assertTrue(retrying.await(2, TimeUnit.SECONDS))
            session.cancelNetwork()
            assertTrue(result.get(2, TimeUnit.SECONDS))
            assertEquals(1, factory.attempts)
            assertFalse(output.exists())
        } finally {
            session.cancelNetwork()
            executor.shutdownNow()
        }
    }

    private class Factory(val action: (Int, Socket, WebSocketListener) -> Unit) : WebSocket.Factory {
        var attempts = 0
        val sockets = mutableListOf<Socket>()
        override fun newWebSocket(request: Request, listener: WebSocketListener): WebSocket =
            Socket(request).also { sockets += it; action(++attempts, it, listener) }
    }

    private class Socket(private val original: Request) : WebSocket {
        val messages = mutableListOf<String>()
        var cancelled = false
        override fun request() = original
        override fun queueSize() = 0L
        override fun send(text: String): Boolean { messages += text; return true }
        override fun send(bytes: ByteString) = true
        override fun close(code: Int, reason: String?) = true
        override fun cancel() { cancelled = true }
    }

    private fun response(request: Request, code: Int) = Response.Builder().request(request)
        .protocol(Protocol.HTTP_1_1).code(code).message("Fixture").body("".toResponseBody()).build()

    private fun metadata(listener: WebSocketListener, socket: WebSocket, offset: Long) =
        listener.onMessage(socket, "Path:audio.metadata\r\n\r\n" +
            """{"Metadata":[{"Type":"WordBoundary","Data":{"Offset":$offset,"text":{"Text":"Hello"}}}]}""")

    private fun audio(listener: WebSocketListener, socket: WebSocket, value: String) {
        val header = "Path:audio\r\nContent-Type:audio/mpeg\r\n".toByteArray()
        listener.onMessage(socket, Buffer().writeShort(header.size).write(header).writeUtf8(value).readByteString())
    }
}
