package com.speakaloud.app.speech

import java.io.File
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import android.speech.tts.TextToSpeech

internal class SpeechRequest(
    val text: String, val voice: VoiceChoice, val speed: Float, val directory: File,
) {
    val session = SpeechSession()
    val chunks = SpeechText.chunksForEngine(text, voice.engine)
    var nextChunk = 0
    var initialized = false
    var platform: TextToSpeech? = null
    private val playbackClaimed = AtomicBoolean(false)
    private val participants = AtomicInteger(2)

    fun matches(text: String, voice: VoiceChoice, speed: Float) =
        this.text == text && this.voice.id == voice.id && this.voice.engine == voice.engine &&
            this.speed == speed && !session.audio.failed

    fun claimPlayback() { check(playbackClaimed.compareAndSet(false, true)) }

    fun discardUnplayed() {
        if (playbackClaimed.compareAndSet(false, true)) finished()
    }

    fun finished() {
        if (participants.decrementAndGet() == 0) directory.deleteRecursively()
    }
}
