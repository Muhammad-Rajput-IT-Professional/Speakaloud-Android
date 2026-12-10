package com.speakaloud.app.speech

import android.media.MediaPlayer
import android.speech.tts.TextToSpeech
import okhttp3.Call
import okhttp3.WebSocket
import java.io.File
import java.util.concurrent.CancellationException
import java.util.concurrent.atomic.AtomicBoolean

internal class SpeechSession {
    val audio = SpeechBuffer<PreparedSpeech>(32) { it.durationMillis }
    val cancelled = AtomicBoolean(false)
    @Volatile var paused = false
    @Volatile var call: Call? = null
    @Volatile var socket: WebSocket? = null
    @Volatile var tts: TextToSpeech? = null
    // Accessed only on the main thread.
    var player: MediaPlayer? = null
    @Volatile var playerReady = false
    @Volatile var startedPlayback = false
    @Volatile var remainingMillis = 0L

    fun check() {
        if (cancelled.get() || Thread.currentThread().isInterrupted) throw CancellationException()
    }

    fun awaitResume() {
        while (paused) {
            check()
            Thread.sleep(40)
        }
        check()
    }

    fun cancelNetwork() {
        cancelled.set(true)
        audio.cancel()
        call?.cancel()
        socket?.cancel()
    }

}

internal data class PreparedSpeech(
    val file: File, val chunk: SpeechChunk, val marks: List<SpeechMark>,
    val durationMillis: Long = 0,
) : AutoCloseable {
    override fun close() { file.delete() }
}
