package com.speakaloud.app.speech

import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.content.ServiceConnection
import android.os.Bundle
import android.os.Handler
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import java.io.File
import java.util.Collections
import java.util.Locale
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

internal class AndroidSpeech(private val context: Context, private val main: Handler) {
    fun voices(session: SpeechSession, warning: (String) -> Unit): List<VoiceChoice> {
        val result = mutableListOf<VoiceChoice>()
        val services = context.packageManager.queryIntentServices(
            Intent(TextToSpeech.Engine.INTENT_ACTION_TTS_SERVICE), 0,
        ).distinctBy { it.serviceInfo.packageName }
        for (service in services) {
            session.check()
            val pkg = service.serviceInfo.packageName
            var tts: TextToSpeech? = null
            try {
                tts = open(pkg, session)
                val label = service.loadLabel(context.packageManager).toString()
                tts.voices.orEmpty().sortedBy { it.name }.forEach { voice ->
                    if (!voice.isNetworkConnectionRequired &&
                        TextToSpeech.Engine.KEY_FEATURE_NOT_INSTALLED !in voice.features.orEmpty()
                    ) {
                        result += androidVoiceChoice(voice.name, voice.locale, pkg, label)
                    }
                }
            } catch (e: java.util.concurrent.CancellationException) {
                throw e
            } catch (_: Exception) {
                warning("Could not load voices from $pkg")
            } finally {
                val instance = tts
                session.tts = null
                if (instance != null) main.post { instance.shutdown() }
            }
        }
        return result
    }

    fun open(pkg: String, session: SpeechSession): TextToSpeech {
        val ready = CountDownLatch(1)
        val result = AtomicReference<TextToSpeech>()
        val status = AtomicInteger(TextToSpeech.ERROR)
        main.post {
            if (session.cancelled.get()) {
                ready.countDown()
            } else {
                try {
                    val tts = TextToSpeech(SelectedEngineContext(context, pkg), {
                        status.set(it)
                        ready.countDown()
                    }, pkg)
                    result.set(tts)
                    session.tts = tts
                } catch (_: Exception) {
                    ready.countDown()
                }
            }
        }
        try {
            waitFor(ready, session, 15, "Android speech engine did not initialize")
            check(status.get() == TextToSpeech.SUCCESS) { "Android speech engine $pkg is unavailable" }
            return checkNotNull(result.get()) { "Android speech engine unavailable" }
        } catch (e: Exception) {
            main.post {
                result.get()?.shutdown()
                if (session.tts === result.get()) session.tts = null
            }
            throw e
        }
    }

    fun synthesize(
        tts: TextToSpeech, chunk: SpeechChunk, file: File, session: SpeechSession,
    ): List<SpeechMark> {
        val complete = CountDownLatch(1)
        val error = AtomicReference<String>()
        val sampleRate = AtomicInteger(0)
        val frames = Collections.synchronizedList(mutableListOf<Triple<Int, Int, Int>>())
        val id = UUID.randomUUID().toString()
        tts.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
            override fun onStart(utteranceId: String?) = Unit
            override fun onDone(utteranceId: String?) { if (utteranceId == id) complete.countDown() }
            @Deprecated("Android legacy callback")
            override fun onError(utteranceId: String?) { onError(utteranceId, TextToSpeech.ERROR) }
            override fun onError(utteranceId: String?, errorCode: Int) {
                if (utteranceId == id) {
                    error.set("Android synthesis failed (code $errorCode)")
                    complete.countDown()
                }
            }
            override fun onBeginSynthesis(utteranceId: String?, rate: Int, format: Int, channels: Int) {
                if (utteranceId == id) sampleRate.set(rate)
            }
            override fun onRangeStart(utteranceId: String?, start: Int, end: Int, frame: Int) {
                if (utteranceId == id && start >= 0 && end in start..chunk.text.length && frame >= 0) {
                    frames += Triple(frame, chunk.start + start, chunk.start + end)
                }
            }
            override fun onStop(utteranceId: String?, interrupted: Boolean) {
                if (utteranceId == id) {
                    error.set("Android synthesis stopped")
                    complete.countDown()
                }
            }
        })
        session.check()
        val options = Bundle().apply {
            putString(TextToSpeech.Engine.KEY_FEATURE_EMBEDDED_SYNTHESIS, "true")
            putString(TextToSpeech.Engine.KEY_FEATURE_NETWORK_SYNTHESIS, "false")
        }
        check(tts.synthesizeToFile(chunk.text, options, file, id) == TextToSpeech.SUCCESS) {
            "Android engine rejected synthesis"
        }
        waitFor(complete, session, 120, "Android speech synthesis timed out")
        error.get()?.let { throw IllegalStateException(it) }
        check(file.length() > 44) { "Android speech engine returned no audio" }
        val rate = sampleRate.get()
        return if (rate > 0) synchronized(frames) {
            frames.map { SpeechMark(it.first * 1000L / rate, it.second, it.third) }.sortedBy { it.millis }
        } else emptyList()
    }
}

internal fun androidWordMarks(
    chunk: SpeechChunk, nativeMarks: List<SpeechMark>, session: SpeechSession,
    align: () -> List<SpeechMark>,
): List<SpeechMark> {
    session.check()
    val marks = if (WordTiming.isWordLevel(chunk, nativeMarks)) nativeMarks else align()
    session.check()
    return marks
}

internal fun androidVoiceChoice(name: String, locale: Locale, pkg: String, label: String) = VoiceChoice(
    name, "$label · ${locale.toLanguageTag()} · $name", "android:$pkg",
    provider = voiceProviderLabel("android:$pkg", label), languageTag = locale.toLanguageTag(),
)

// The public TTS constructor otherwise silently binds the default engine if selection fails.
internal class SelectedEngineContext(context: Context, private val engine: String) : ContextWrapper(context) {
    override fun bindService(service: Intent, conn: ServiceConnection, flags: Int): Boolean {
        val target = service.component?.packageName ?: service.`package`
        if (service.action == TextToSpeech.Engine.INTENT_ACTION_TTS_SERVICE && target != engine) return false
        return super.bindService(service, conn, flags)
    }

    override fun getApplicationContext(): Context = this
}

internal fun waitFor(
    latch: CountDownLatch, session: SpeechSession, seconds: Long, timeout: String,
) {
    val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(seconds)
    while (!latch.await(80, TimeUnit.MILLISECONDS)) {
        session.check()
        check(System.nanoTime() < deadline) { timeout }
    }
    session.check()
}
