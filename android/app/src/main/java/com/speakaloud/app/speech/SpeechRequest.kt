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
    @Volatile var generatedThrough = 0
    @Volatile var replayFloor = 0
        private set
    private val replay = linkedMapOf<Int, PreparedSpeech>()
    private val playbackClaimed = AtomicBoolean(false)
    private val participants = AtomicInteger(2)

    fun matches(text: String, voice: VoiceChoice, speed: Float) =
        this.text == text && this.voice.id == voice.id && this.voice.engine == voice.engine &&
            this.speed == speed && !session.audio.failed && !session.cancelled.get()

    fun claimPlayback() { check(playbackClaimed.compareAndSet(false, true)) }

    fun startAt(offset: Int) {
        nextChunk = chunks.indexOfFirst { it.end > offset }.coerceAtLeast(0)
        replayFloor = chunks[nextChunk].start
    }

    fun replayAt(offset: Int): PreparedSpeech? =
        replay.values.firstOrNull { offset in it.chunk.start until it.chunk.end }

    @Synchronized
    fun seek(offset: Int): Boolean = offset in replayFloor until generatedThrough && session.requestSeek(offset)

    @Synchronized
    fun remember(clip: PreparedSpeech) {
        replay[clip.chunk.start] = clip
        // Keep recent audio for backward taps without accumulating an entire long document.
        while (replay.size > 24) {
            val oldest = replay.keys.first()
            val pending = session.seekOffset.get()
            if (pending in replay.getValue(oldest).chunk.let { it.start until it.end }) break
            val removed = replay.remove(oldest)!!
            replayFloor = removed.chunk.end
            removed.close()
        }
    }

    fun discardUnplayed() {
        if (playbackClaimed.compareAndSet(false, true)) finished()
    }

    fun finished() {
        if (participants.decrementAndGet() == 0) directory.deleteRecursively()
    }
}
