package com.speakaloud.app.speech

import android.content.Context
import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowMediaPlayer
import org.robolectric.shadows.util.DataSource
import okhttp3.*
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import okio.ByteString
import java.io.File
import java.lang.reflect.InvocationTargetException
import java.util.concurrent.Executors
import java.util.concurrent.Future
import java.util.concurrent.TimeUnit

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class SpeechPlaybackTest {
    private lateinit var controller: SpeechController
    private lateinit var directory: File
    private val worker = Executors.newSingleThreadExecutor()
    private val session = SpeechSession().apply { paused = true }
    private val voice = VoiceChoice("test", "Test voice", "edge")

    @Before fun setup() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        directory = File(context.cacheDir, "playback-regression").apply { mkdirs() }
        controller = SpeechController(context, object : SpeechController.Listener {
            override fun onStatus(message: String) = Unit
            override fun onRange(start: Int, end: Int) = Unit
            override fun onDone() = Unit
            override fun onError(message: String) = Unit
        })
        field("current").set(controller, session)
    }

    @After fun cleanup() {
        controller.close()
        worker.shutdownNow()
        directory.deleteRecursively()
        shadowOf(Looper.getMainLooper()).idle()
    }

    @Test fun releasingReadyFlagAfterLongPlaybackDoesNotRestartPreparationTimeout() {
        val playback = play("long.mp3")
        waitUntil { session.playerReady }
        Thread.sleep(100)
        val player = session.player!!
        session.playerReady = false
        Thread.sleep(120)
        assertFalse("A prepared clip must not time out during its completion callback", playback.isDone)
        shadowOf(player).invokeCompletionListener()
        playback.get(2, TimeUnit.SECONDS)
    }

    @Test fun audioThatActuallyNeverPreparesStillTimesOut() {
        val playback = play("unprepared.mp3", delay = 60_000)
        waitUntil { session.player != null }
        val failure = assertThrows(java.util.concurrent.ExecutionException::class.java) {
            playback.get(2, TimeUnit.SECONDS)
        }
        assertTrue(failure.cause!!.message!!.contains("preparation timed out"))
    }

    @Test fun lateCompletionFromOldClipCannotReleaseFollowingPlayer() {
        val first = play("first.mp3")
        waitUntil { session.playerReady }
        val oldPlayer = session.player!!
        val oldCompletion = shadowOf(oldPlayer).onCompletionListener
        oldCompletion.onCompletion(oldPlayer)
        first.get(2, TimeUnit.SECONDS)
        val second = play("second.mp3")
        waitUntil { session.playerReady }
        val currentPlayer = session.player!!
        oldCompletion.onCompletion(oldPlayer)
        assertSame(currentPlayer, session.player)
        assertTrue(session.playerReady)
        shadowOf(currentPlayer).invokeCompletionListener()
        second.get(2, TimeUnit.SECONDS)
    }

    @Test fun pageHandoffUsesPreparedSessionInsteadOfStartingAnotherSynthesisRequest() {
        val request = SpeechRequest("Prepared next page.", voice, 1.76f, File(directory, "next").apply { mkdirs() })
        request.session.paused = true
        request.audioFinished()
        field("upcoming").set(controller, listOf(request))
        controller.speak(request.text, voice, 1.76f)
        assertSame(request.session, field("current").get(controller))
        assertEquals(emptyList<SpeechRequest>(), field("upcoming").get(controller))
        controller.stop()
        waitUntil { !request.directory.exists() }
    }

    @Test fun stoppingDisposesNextPageEvenIfItsPlaybackNeverStarted() {
        val request = SpeechRequest("Prepared next page.", voice, 1.76f, File(directory, "next").apply { mkdirs() })
        val file = File(request.directory, "queued.mp3").apply { writeText("prepared audio") }
        request.session.audio.put(PreparedSpeech(file, SpeechChunk(request.text, 0), emptyList()))
        request.audioFinished()
        field("upcoming").set(controller, listOf(request))
        controller.stop()
        assertTrue(request.session.cancelled.get())
        assertFalse(file.exists())
        assertFalse(request.directory.exists())
    }

    @Test fun changingVoiceOrSpeedDiscardsPreparedPageInsteadOfPlayingOldSettings() {
        listOf(voice.copy(id = "another voice") to 1.76f, voice to 2f).forEachIndexed { index, (selected, speed) ->
            val request = SpeechRequest("Prepared next page.", voice, 1.76f,
                File(directory, "settings-$index").apply { mkdirs() })
            request.session.paused = true
            request.audioFinished()
            field("upcoming").set(controller, listOf(request))
            controller.speak(request.text, selected, speed)
            assertNotSame(request.session, field("current").get(controller))
            assertTrue(request.session.cancelled.get())
            assertFalse(request.directory.exists())
            controller.stop()
        }
    }

    @Test fun pageHandoffRetainsSecondPreparedPageAndStopDisposesBoth() {
        val requests = (1..2).map {
            SpeechRequest("Prepared page $it.", voice, 1.76f,
                File(directory, "ahead-$it").apply { mkdirs() }).apply {
                session.paused = true
                audioFinished()
            }
        }
        field("upcoming").set(controller, requests)
        controller.speak(requests[0].text, voice, 1.76f)
        assertSame(requests[0].session, field("current").get(controller))
        assertEquals(listOf(requests[1]), field("upcoming").get(controller))
        assertFalse(requests[1].session.paused)
        controller.stop()
        waitUntil { requests.none { it.directory.exists() } }
        assertTrue(requests.all { it.session.cancelled.get() })
    }

    @Test fun invalidRequestDisposesAllPreparedPages() {
        val requests = (1..2).map {
            SpeechRequest("Prepared page $it.", voice, 1f,
                File(directory, "invalid-$it").apply { mkdirs() }).apply { audioFinished() }
        }
        field("upcoming").set(controller, requests)
        controller.speak("Invalid speed.", voice, Float.NaN)
        assertEquals(emptyList<SpeechRequest>(), field("upcoming").get(controller))
        assertTrue(requests.none { it.directory.exists() })
    }

    @Test fun wordJumpSeeksExistingAudioAndKeepsFollowingPagesForEveryProvider() {
        listOf("edge", "android:test", "kokoro", "piper").forEachIndexed { index, engine ->
            val selected = voice.copy(engine = engine)
            val text = "First section with words then second section and last section."
            val request = buffered(text, selected, "seek-$index")
            val following = buffered("Following prepared page.", selected, "following-$index")
            field("upcoming").set(controller, listOf(request, following))
            controller.speak(text, selected, 1f)
            waitUntil { request.session.startedPlayback }
            val file = request.directory.listFiles()!!.single()
            val target = text.indexOf("second")
            controller.speak(text, selected, 1f, target)
            waitUntil {
                request.session.player?.currentPosition?.let { it >= 200 } == true
            }
            assertSame(request.session, field("current").get(controller))
            assertEquals(listOf(following), upcoming())
            assertTrue(file.exists())
            assertEquals(1, request.directory.listFiles()!!.size)
            controller.speak(text, selected, 1f, 0)
            waitUntil { request.session.playerReady && request.session.player?.currentPosition == 0 }
            assertSame(request.session, field("current").get(controller))
            controller.stop()
            waitUntil { !request.directory.exists() && !following.directory.exists() }
        }
    }

    @Test fun jumpsAcrossBufferedClipsCanReplayEarlierClipWithoutRegeneration() {
        val selected = voice.copy(engine = "piper")
        val text = (1..18).joinToString(" ") { "Sentence $it has several words to read." }
        val request = buffered(text, selected, "multi-seek")
        assertTrue(request.chunks.size >= 3)
        field("upcoming").set(controller, listOf(request))
        controller.speak(text, selected, 1f)
        waitUntil { request.session.startedPlayback }
        val firstPlayer = request.session.player!!
        controller.speak(text, selected, 1f, request.chunks[2].start)
        waitUntil { request.session.playerReady && request.session.player !== firstPlayer }
        val thirdPlayer = request.session.player!!
        assertTrue(request.directory.listFiles()!!.size >= 3)
        controller.speak(text, selected, 1f, 0)
        waitUntil { request.session.playerReady && request.session.player !== thirdPlayer }
        assertSame(request.session, field("current").get(controller))
        assertEquals(request.chunks.size, request.directory.listFiles()!!.size)
        controller.stop()
        waitUntil { !request.directory.exists() }
    }

    @Test fun navigatingPageCanStopCurrentAudioWithoutDiscardingPreparedNextPage() {
        val next = buffered("Ready next page.", voice, "navigation-next")
        field("upcoming").set(controller, listOf(next))
        controller.stop(preservePrepared = true)
        assertEquals(listOf(next), upcoming())
        assertFalse(next.session.cancelled.get())
        controller.speak(next.text, voice, 1f, next.text.indexOf("next"))
        waitUntil { next.session.startedPlayback }
        assertSame(next.session, field("current").get(controller))
    }

    private fun buffered(text: String, selected: VoiceChoice, name: String): SpeechRequest {
        val request = SpeechRequest(text, selected, 1f, File(directory, name).apply { mkdirs() })
        request.chunks.forEachIndexed { index, chunk ->
            val file = File(request.directory, "$index.mp3").apply { writeText("audio fixture") }
            ShadowMediaPlayer.addMediaInfo(DataSource.toDataSource(file.absolutePath),
                ShadowMediaPlayer.MediaInfo(60_000, 0))
            val marks = WordTiming.words(chunk).mapIndexed { i, word ->
                SpeechMark(i * 100L, word.start, word.end)
            }
            request.session.audio.put(PreparedSpeech(file, chunk, marks, 60_000))
            request.generatedThrough = chunk.end
        }
        request.audioFinished()
        return request
    }

    @Test fun replayCacheIsBoundedAndStoppingStillRemovesAllRetainedAudio() {
        val request = SpeechRequest("Word ".repeat(30), voice, 1f, File(directory, "bounded").apply { mkdirs() })
        val files = (0..25).map { index ->
            val file = File(request.directory, "$index.mp3").apply { writeText("audio") }
            request.remember(PreparedSpeech(file, SpeechChunk("Word ", index * 5), emptyList()))
            file
        }
        assertTrue(files.take(2).none { it.exists() })
        assertTrue(files.drop(2).all { it.exists() })
        assertEquals(10, request.replayFloor)
        assertNull(request.replayAt(0))
        assertNotNull(request.replayAt(10))
        request.generatedThrough = 140
        assertTrue(request.seek(10))
        val extra = File(request.directory, "26.mp3").apply { writeText("audio") }
        request.remember(PreparedSpeech(extra, SpeechChunk("Word ", 130), emptyList()))
        assertTrue("A pending backward seek must protect its clip from eviction", files[2].exists())
        assertEquals(10, request.session.seekOffset.getAndSet(-1))
        assertNotNull(request.replayAt(10))
        val following = File(request.directory, "27.mp3").apply { writeText("audio") }
        request.remember(PreparedSpeech(following, SpeechChunk("Word ", 135), emptyList()))
        assertFalse(files[2].exists())
        request.finished()
        request.discardUnplayed()
        assertFalse(request.directory.exists())
    }

    @Test fun uncachedFarJumpStartsAtTargetChunkWithoutDiscardingFollowingPage() {
        val selected = voice.copy(engine = "piper")
        val text = (1..30).joinToString(" ") { "Sentence $it has several words to read." }
        val old = SpeechRequest(text, selected, 1f, File(directory, "uncached").apply { mkdirs() })
        val following = buffered("Following prepared page.", selected, "uncached-following")
        field("activeRequest").set(controller, old)
        field("current").set(controller, old.session)
        field("upcoming").set(controller, listOf(following))
        val target = old.chunks[3].start
        controller.speak(text, selected, 1f, target)
        val replacement = field("activeRequest").get(controller) as SpeechRequest
        assertNotSame(old, replacement)
        assertEquals(3, replacement.nextChunk)
        assertEquals(listOf(following), upcoming())
        assertTrue(old.session.cancelled.get())
        old.finished()
        old.finished()
    }

    @Test fun failedPreloadIsReplacedInsteadOfReplayingItsCachedNetworkFailure() {
        val request = SpeechRequest("Prepared next page.", voice, 1.76f,
            File(directory, "failed-ahead").apply { mkdirs() })
        request.session.audio.finish(java.io.IOException("Temporary connection loss"))
        request.finished()
        field("upcoming").set(controller, listOf(request))
        controller.prepareAhead(listOf(request.text), voice, 1.76f)
        val replaced = field("upcoming").get(controller) as List<*>
        assertNotSame(request, replaced.single())
        assertTrue(request.session.cancelled.get())
        assertFalse(request.directory.exists())
    }

    @Test fun stalledCloudPageDoesNotBlockAudioForTheOtherUpcomingPage() {
        useDelayedCloud()
        controller.prepareAhead(listOf("Delayed page.", "Ready page."), cloudVoice, 1f)
        val requests = upcoming()
        waitUntil { requests[1].session.audio.weight > 0 }
        assertEquals(0L, requests[0].session.audio.weight)
        assertTrue(requests[1].session.audio.weight > 0)
    }

    @Test fun bufferedHandoffStartsWhileTheFollowingCloudPageIsStillWaiting() {
        useDelayedCloud()
        controller.prepareAhead(listOf("Ready page.", "Delayed page."), cloudVoice, 1f)
        val requests = upcoming()
        waitUntil { requests[0].session.audio.weight > 0 }
        val request = requests[0]
        val audio = request.directory.listFiles()!!.single()
        ShadowMediaPlayer.addMediaInfo(DataSource.toDataSource(audio.absolutePath),
            ShadowMediaPlayer.MediaInfo(60_000, 0))
        controller.speak(request.text, cloudVoice, 1f)
        waitUntil { request.session.startedPlayback }
        assertSame(request.session, field("current").get(controller))
        assertEquals(listOf(requests[1]), upcoming())
        assertEquals(0L, requests[1].session.audio.weight)
    }

    @Test fun closingWithInFlightCloudPagesCancelsAndWaitsForTheirFilesToBeReleased() {
        useDelayedCloud()
        controller.prepareAhead(listOf("Delayed page one.", "Delayed page two."), cloudVoice, 1f)
        val requests = upcoming()
        waitUntil { requests.all { it.session.socket != null } }
        controller.close()
        waitUntil { (field("worker").get(controller) as java.util.concurrent.ExecutorService).isTerminated }
        assertTrue(requests.all { it.session.cancelled.get() })
        assertTrue(requests.none { it.directory.exists() })
        assertTrue((field("cloud").get(controller) as java.util.concurrent.ExecutorService).isTerminated)
    }

    private val cloudVoice = VoiceChoice("Microsoft Server Speech Text to Speech Voice (en-US, AndrewNeural)",
        "Andrew", "edge")

    @Suppress("UNCHECKED_CAST")
    private fun upcoming() = field("upcoming").get(controller) as List<SpeechRequest>

    private fun useDelayedCloud() {
        session.paused = false
        val client = field("client").get(controller) as OkHttpClient
        val sockets = WebSocket.Factory { request, listener ->
            object : WebSocket {
                override fun request() = request
                override fun queueSize() = 0L
                override fun send(text: String): Boolean {
                    if (text.contains("Path:ssml") && !text.contains("Delayed page")) {
                        val header = "Path:audio\r\nContent-Type:audio/mpeg\r\n".toByteArray()
                        listener.onMessage(this, Buffer().writeShort(header.size).write(header)
                            .writeUtf8("Fixture audio").readByteString())
                        listener.onMessage(this, "Path:turn.end\r\n\r\n")
                    }
                    return true
                }
                override fun send(bytes: ByteString) = true
                override fun close(code: Int, reason: String?) = true
                override fun cancel() = Unit
            }.also {
                listener.onOpen(it, Response.Builder().request(request).protocol(Protocol.HTTP_1_1)
                    .code(101).message("Fixture").body("".toResponseBody()).build())
            }
        }
        field("edge").set(controller, EdgeSpeech(client, sockets))
    }

    private fun SpeechRequest.audioFinished() {
        session.audio.finish()
        finished()
    }

    private fun field(name: String) = SpeechController::class.java.getDeclaredField(name).apply { isAccessible = true }

    private fun play(name: String, delay: Int = 0): Future<*> {
        val file = File(directory, name).apply { writeText("audio fixture") }
        ShadowMediaPlayer.addMediaInfo(DataSource.toDataSource(file.absolutePath),
            ShadowMediaPlayer.MediaInfo(60_000, delay))
        val method = SpeechController::class.java.declaredMethods.single { it.name == "play" }.apply { isAccessible = true }
        return worker.submit {
            try {
                method.invoke(controller, file, SpeechChunk("A sentence.", 0), emptyList<SpeechMark>(), session,
                    TimeUnit.MILLISECONDS.toNanos(20), 0)
            } catch (error: InvocationTargetException) {
                throw error.targetException
            }
        }
    }

    private fun waitUntil(condition: () -> Boolean) {
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(3)
        while (!condition()) {
            check(System.nanoTime() < deadline) { "Timed out waiting for test playback" }
            shadowOf(Looper.getMainLooper()).idle()
            Thread.sleep(2)
        }
    }
}
