package com.speakaloud.app.speech

import android.content.Context
import android.content.Intent
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.media.MediaPlayer
import android.media.MediaMetadataRetriever
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import android.speech.tts.TextToSpeech
import com.k2fsa.sherpa.onnx.GenerationConfig
import okhttp3.OkHttpClient
import java.io.File
import java.util.UUID
import java.util.concurrent.CancellationException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference

/**
 * Catalog metadata is descriptive only; synthesis still uses the original id and engine.
 * Android does not expose voice gender, so native catalogs leave it [VoiceGender.NOT_PROVIDED].
 */
data class VoiceChoice(
    val id: String,
    val label: String,
    val engine: String,
    val provider: String = voiceProviderLabel(engine),
    val languageTag: String? = null,
    val gender: VoiceGender = VoiceGender.NOT_PROVIDED,
)
typealias Listener = SpeechController.Listener

data class LocalModelInfo(
    val name: String,
    val downloadBytes: Long,
    val voiceIds: Set<String>,
    val installed: Boolean,
)

/**
 * All events and voice-list snapshots arrive on the main thread. Public operations are asynchronous.
 * Own one instance per foreground reader and close it with the Activity.
 *
 * Integration: minSdk 26; INTERNET permission and a package-visibility query for
 * android.intent.action.TTS_SERVICE are required. No storage or recording permission is used.
 * Dependencies: OkHttp 4.12.0, commons-compress 1.27.1, official sherpa-onnx 2.0.3 AAR,
 * and official piper-phonemize 1.6.1 AAR (GPL-3.0-or-later).
 *
 * Engine identifiers are edge, kokoro, piper and android:<installed package>. The latter exposes
 * only installed non-network voices and explicitly requests embedded synthesis. Engines are never
 * substituted. Edge receives reading text in speak()/prepareNext(); discovery sends no content.
 * Local models are downloaded only for reading, SHA-256 verified,
 * and atomically installed in noBackupFilesDir. Audio is ephemeral and deleted after playback.
 * Local pronunciation uses genuine offline eSpeak-NG G2P, including unfamiliar names and numbers.
 * Its packaged data is extracted atomically on first local Read; no finite word dictionary is used.
 *
 * Speed is a finite multiplier in 0.25..3.0. Pause/resume preserves the decoded audio position for
 * every engine (Android engines synthesize to WAV first). Ranges use UTF-16 indices in the original
 * input: timed words for Edge and local voices; Android keeps native word timings when available,
 * otherwise its WAV is aligned offline using the bundled English acoustic model. Alignment and
 * local synthesis share the serial worker; first use installs bundled timing/pronunciation data.
 * Native inference can finish its current bounded chunk after stop, but cannot play or emit events.
 */
class SpeechController(context: Context, private val listener: Listener) : AutoCloseable {
    interface Listener {
        fun onStatus(message: String)
        fun onRange(start: Int, end: Int)
        fun onDone()
        fun onError(message: String)
    }

    private val context = context.applicationContext
    private val main = Handler(Looper.getMainLooper())
    private val worker = Executors.newSingleThreadExecutor()
    private val cloud = Executors.newFixedThreadPool(3)
    private val playback = Executors.newSingleThreadExecutor()
    private val catalog = Executors.newFixedThreadPool(2)
    private val client = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS).readTimeout(45, TimeUnit.SECONDS)
        .callTimeout(30, TimeUnit.MINUTES).build()
    private val android = AndroidSpeech(this.context, main)
    private val edge = EdgeSpeech(client)
    private val models = LocalModels(this.context, client)
    private val audio = this.context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
    private val cacheRoot = File(this.context.cacheDir, "speech-audio")
    private val cache = File(cacheRoot, UUID.randomUUID().toString())
    private val attributes = AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA)
        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build()
    private var current: SpeechSession? = null
    private var upcoming = emptyList<SpeechRequest>()
    private var activeRequest: SpeechRequest? = null
    @Volatile private var generationOrder = emptyList<SpeechRequest>()
    private val producers = mutableListOf<SpeechRequest>()
    private val generating = mutableSetOf<SpeechRequest>()
    private var closing = false
    private val generationQueued = AtomicBoolean(false)
    private var discovery: List<SpeechSession> = emptyList()
    private var discoveryVersion = 0
    private var closed = false
    private var hasFocus = false
    private var focusRequested = false
    private var focusPaused = false
    private val focus = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
        .setAudioAttributes(attributes).setWillPauseWhenDucked(true)
        .setOnAudioFocusChangeListener({ change ->
            if (focusRequested && !closed) when (change) {
                AudioManager.AUDIOFOCUS_LOSS -> {
                    hasFocus = false
                    stopOnMain("Stopped: audio focus lost")
                }
                AudioManager.AUDIOFOCUS_LOSS_TRANSIENT, AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK -> {
                    current?.let { session ->
                        if (!session.paused) {
                            focusPaused = true
                            session.paused = true
                            upcoming.forEach { it.session.paused = true }
                            pausePlayer(session)
                            listener.onStatus("Paused: another app needs audio")
                        }
                    }
                }
                AudioManager.AUDIOFOCUS_GAIN -> {
                    hasFocus = true
                    if (focusPaused) {
                        focusPaused = false
                        current?.let {
                            it.paused = false
                            upcoming.forEach { it.session.paused = false }
                            wakeGeneration()
                            try {
                                startPlayer(it)
                                listener.onStatus("Resumed")
                            } catch (e: Exception) {
                                stopOnMain(null)
                                listener.onError(e.message ?: "Could not resume playback")
                            }
                        }
                    }
                }
            }
        }, main).build()

    init {
        worker.execute {
            synchronized(cacheInitialization) {
                if (!cacheInitialized) {
                    cacheRoot.deleteRecursively()
                    cacheInitialized = true
                }
            }
        }
    }

    /**
     * Progressive snapshots: local choices immediately, installed Android engines and Edge catalog
     * independently as each completes. This never installs or downloads a speech model.
     */
    fun loadVoices(callback: (List<VoiceChoice>) -> Unit) = onMain {
        if (closed) return@onMain
        discovery.forEach { cancel(it) }
        val version = ++discoveryVersion
        val nativeSession = SpeechSession()
        val edgeSession = SpeechSession()
        discovery = listOf(nativeSession, edgeSession)
        var nativeVoices: List<VoiceChoice> = emptyList()
        var edgeVoices: List<VoiceChoice> = emptyList()
        fun publish() {
            if (!closed && version == discoveryVersion) {
                callback(nativeVoices + edgeVoices + LocalModels.voices.map { it.choice })
            }
        }
        publish()
        catalog.execute {
            try {
                val found = android.voices(nativeSession) { warning ->
                    main.post { if (!closed && version == discoveryVersion) listener.onStatus(warning) }
                }
                main.post { nativeVoices = found; publish() }
            } catch (_: CancellationException) {
            } catch (_: Exception) {
                main.post {
                    if (!closed && version == discoveryVersion) listener.onStatus("Android voice discovery failed")
                }
            }
        }
        catalog.execute {
            try {
                val found = edge.voices(edgeSession)
                main.post { edgeVoices = found; publish() }
            } catch (_: CancellationException) {
            } catch (_: Exception) {
                main.post {
                    if (!closed && version == discoveryVersion) {
                        listener.onStatus("Edge catalog unavailable — check connection and reload voices")
                    }
                }
            }
        }
    }

    fun speak(text: String, voice: VoiceChoice, speed: Float, startOffset: Int = 0) = onMain {
        if (closed) return@onMain
        if (text.isBlank() || !speed.isFinite() || speed !in 0.25f..3f) {
            stopOnMain(null)
            listener.onError(if (text.isBlank()) "There is no text to read"
                else "Speech speed must be between 0.25 and 3.0")
            return@onMain
        }
        val offset = startOffset.coerceIn(0, text.lastIndex)
        val sameRequest = activeRequest?.matches(text, voice, speed) == true
        if (com.speakaloud.app.BuildConfig.DEBUG && activeRequest != null)
            Log.d("SpeakaloudTiming", "navigation: same=$sameRequest offset=$offset " +
                "retained=${activeRequest?.replayFloor} prepared=${activeRequest?.generatedThrough}")
        if (sameRequest && seek(offset)) return@onMain
        val index = upcoming.indexOfFirst { it.matches(text, voice, speed) }
        val candidate = upcoming.getOrNull(index)
        val prepared = candidate?.takeIf { offset == 0 || offset < it.generatedThrough }
        val unused = if (index >= 0) upcoming.take(index) + listOfNotNull(candidate.takeIf { prepared == null })
            else if (sameRequest) emptyList() else upcoming
        upcoming = if (index >= 0) upcoming.drop(index + 1) else if (sameRequest) upcoming else emptyList()
        unused.forEach(::discard)
        current?.let(::cancel)
        current = null
        activeRequest = null
        updateGenerationOrder()
        wakeGeneration()
        if (prepared == null) abandonFocus()
        val request = prepared ?: SpeechRequest(text, voice, speed, File(cache, UUID.randomUUID().toString()))
        if (prepared == null) request.startAt(offset)
        val session = request.session
        session.paused = false
        upcoming.forEach { it.session.paused = false }
        current = session
        activeRequest = request
        updateGenerationOrder()
        if (com.speakaloud.app.BuildConfig.DEBUG) Log.d("SpeakaloudTiming",
            "handoff: engine=${voice.engine} prepared=${prepared != null} buffered=${session.audio.weight}ms")
        listener.onStatus(if (prepared != null) "Continuing reading…" else "Preparing ${voice.label}…")
        request.claimPlayback()
        playback.execute {
            try {
                var cursor = offset
                while (true) {
                    session.awaitResume()
                    session.seekOffset.getAndSet(-1).takeIf { it >= 0 }?.let { cursor = it }
                    var clip = request.replayAt(cursor)
                    if (clip == null) {
                        clip = session.audio.take(80)
                        wakeGeneration()
                        if (clip == null) {
                            if (session.audio.ended && session.finishPlayback()) break
                            continue
                        }
                        request.remember(clip)
                    }
                    if (clip.chunk.end <= cursor) continue
                    if (session.seekOffset.get() >= 0) continue
                    session.awaitResume()
                    play(clip.file, clip.chunk, clip.marks, session, startOffset = cursor)
                    cursor = clip.chunk.end
                }
                main.post {
                    if (isCurrent(session)) {
                        if (upcoming.isEmpty()) abandonFocus()
                        current = null
                        activeRequest = null
                        updateGenerationOrder()
                        listener.onStatus("Finished")
                        listener.onDone()
                    }
                }
            } catch (_: CancellationException) {
            } catch (_: InterruptedException) {
                Thread.currentThread().interrupt()
            } catch (e: Throwable) {
                if (e is VirtualMachineError || e is ThreadDeath) throw e
                main.post {
                    if (isCurrent(session)) {
                        stopOnMain(null)
                        listener.onError(e.message?.take(240) ?: "Selected speech engine failed")
                    }
                }
            } finally {
                session.audio.cancel()
                request.finished()
            }
        }
        if (prepared == null) produce(request) else wakeGeneration()
    }

    fun seek(offset: Int): Boolean {
        check(Looper.myLooper() == Looper.getMainLooper())
        val request = activeRequest ?: return false
        val session = request.session
        if (!request.seek(offset)) return false
        session.interruptPlayback?.invoke()
        session.paused = false
        upcoming.forEach { it.session.paused = false }
        listener.onStatus("Reading")
        wakeGeneration()
        return true
    }

    fun prepareNext(text: String, voice: VoiceChoice, speed: Float) =
        prepareAhead(listOf(text), voice, speed)

    fun prepareAhead(texts: List<String>, voice: VoiceChoice, speed: Float) = onMain {
        if (closed || !speed.isFinite() || speed !in 0.25f..3f) return@onMain
        val remaining = upcoming.toMutableList()
        upcoming = texts.filter { it.isNotBlank() }.take(2).map { text ->
            val existing = remaining.firstOrNull { it.matches(text, voice, speed) }
            if (existing != null) {
                remaining.remove(existing)
                existing
            } else SpeechRequest(text, voice, speed, File(cache, UUID.randomUUID().toString())).also {
                it.session.paused = current?.paused ?: false
                produce(it)
            }
        }
        remaining.forEach(::discard)
        updateGenerationOrder()
        wakeGeneration()
    }

    private fun produce(request: SpeechRequest) {
        worker.execute {
            producers += request
            wakeGeneration()
        }
    }

    private fun updateGenerationOrder() {
        generationOrder = listOfNotNull(activeRequest) + upcoming
    }

    private fun wakeGeneration() {
        if (worker.isShutdown || !generationQueued.compareAndSet(false, true)) return
        try {
            worker.execute {
                generationQueued.set(false)
                producers.filter { it.session.cancelled.get() && it !in generating }
                    .toList().forEach { finishProduction(it) }
                if (closing) {
                    finishCloseIfReady()
                    return@execute
                }
                val order = generationOrder
                val index = SpeechLookahead.next(order.map {
                    SpeechLookahead.Page(it.session.audio.weight,
                        it in producers && it !in generating && !it.session.paused && it.session.audio.hasCapacity,
                        it.session.remainingMillis)
                }) ?: return@execute
                val request = order[index]
                if (request.voice.engine == "edge") {
                    // A reconnect on one page must not block synthesis for the other two pages.
                    generating += request
                    cloud.execute {
                        val finished = produceChunk(request)
                        worker.execute {
                            generating -= request
                            if (finished) finishProduction(request)
                            wakeGeneration()
                        }
                    }
                } else if (produceChunk(request)) finishProduction(request)
                wakeGeneration()
            }
        } catch (error: java.util.concurrent.RejectedExecutionException) {
            generationQueued.set(false)
            if (!worker.isShutdown) throw error
        }
    }

    private fun produceChunk(request: SpeechRequest): Boolean {
        val voice = request.voice
        val speed = request.speed
        val directory = request.directory
        val session = request.session
        try {
            session.check()
            if (!request.initialized) {
                check(directory.mkdirs()) { "Cannot create audio cache" }
                request.initialized = true
            }
            val local = if (voice.engine == "kokoro" || voice.engine == "piper") {
                LocalModels.voices.firstOrNull { it.choice.id == voice.id && it.choice.engine == voice.engine }
                    ?: error("Unknown local voice; reload voices")
            } else null
            val native = if (local != null) models.prepare(local, session) { status(session, it) } else null
            if (voice.engine.startsWith("android:") && request.platform == null) {
                val pkg = voice.engine.removePrefix("android:")
                check(pkg.isNotBlank()) { "Android engine not selected" }
                val installed = context.packageManager.queryIntentServices(
                    Intent(TextToSpeech.Engine.INTENT_ACTION_TTS_SERVICE), 0,
                ).any { it.serviceInfo.packageName == pkg }
                check(installed) { "Selected Android speech engine is no longer installed" }
                val platform = android.open(pkg, session)
                request.platform = platform
                val selected = platform.voices.orEmpty().firstOrNull { it.name == voice.id }
                    ?: error("Selected Android voice is unavailable; reload voices")
                check(!selected.isNetworkConnectionRequired) { "Android network voices are disabled; choose Edge explicitly for cloud speech" }
                check(platform.setVoice(selected) == TextToSpeech.SUCCESS) { "Android engine rejected selected voice" }
                check(platform.setSpeechRate(speed) == TextToSpeech.SUCCESS) { "Android engine rejected speech speed" }
                check(platform.voice?.name == selected.name) { "Android engine changed the selected voice" }
                status(session, "Using selected installed Android voice")
            } else check(voice.engine == "edge" || local != null || request.platform != null) { "Unknown speech engine" }
            val platform = request.platform
            val chunk = request.chunks[request.nextChunk]
            val file = File(directory, "${UUID.randomUUID()}.${if (voice.engine == "edge") "mp3" else "wav"}")
            var queued = false
            try {
                val generationStart = SystemClock.elapsedRealtime()
                var duration = 0L
                val marks = when {
                    native != null -> {
                        status(session, "Generating ${voice.label} offline…")
                        val config = GenerationConfig(
                            sid = local!!.sid, speed = speed,
                            phonemeCodepoints = models.phonemes(chunk.text, local, session),
                        )
                        val generated = native.generateWithConfigAndCallback(
                            "", config, nativeSpeechCallback(session),
                        )
                        session.check()
                        check(generated.samples.isNotEmpty()) { "Local model returned no audio for this text" }
                        check(generated.save(file.absolutePath)) { "Could not save local speech audio" }
                        duration = generated.samples.size * 1000L / generated.sampleRate
                        val synthesisMillis = SystemClock.elapsedRealtime() - generationStart
                        val wordMarks = models.wordMarks(generated.samples, generated.sampleRate, chunk, local, session) {
                            status(session, it)
                        }
                        if (com.speakaloud.app.BuildConfig.DEBUG) Log.d("SpeakaloudTiming",
                            "${voice.engine}: audio=${duration}ms synthesis=${synthesisMillis}ms " +
                                "alignment=${SystemClock.elapsedRealtime() - generationStart - synthesisMillis}ms " +
                                "words=${wordMarks.size}")
                        wordMarks
                    }
                    platform != null -> {
                        val nativeMarks = android.synthesize(platform, chunk, file, session)
                        androidWordMarks(chunk, nativeMarks, session) {
                            status(session, "Aligning Android speech words offline…")
                            models.wordMarks(file, chunk,
                                platform.voice?.locale?.toLanguageTag() ?: voice.languageTag ?: "en-US",
                                session) { status(session, it) }
                        }
                    }
                    else -> {
                        status(session, "Requesting selected Edge cloud voice…")
                        edge.synthesize(chunk, voice, speed, file, session) { message ->
                            main.post {
                                if (isCurrent(session) && !session.paused &&
                                    (!session.startedPlayback || session.player == null)) listener.onStatus(message)
                            }
                        }
                    }
                }
                session.check()
                if (duration == 0L) duration = audioDuration(file, chunk, speed)
                request.generatedThrough = chunk.end
                session.audio.put(PreparedSpeech(file, chunk, marks, duration))
                queued = true
                request.nextChunk++
                if (com.speakaloud.app.BuildConfig.DEBUG && voice.engine == "edge") Log.d("SpeakaloudTiming",
                    "edge: request=${directory.name.take(8)} chunk=${request.nextChunk} audio=${duration}ms " +
                        "synthesis=${SystemClock.elapsedRealtime() - generationStart}ms")
            } finally {
                if (!queued) file.delete()
            }
            return request.nextChunk == request.chunks.size
        } catch (_: CancellationException) {
            session.audio.cancel()
            return true
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
            session.audio.cancel()
            return true
        } catch (e: Throwable) {
            if (e is VirtualMachineError || e is ThreadDeath) throw e
            session.audio.finish(e)
            return true
        }
    }

    private fun finishProduction(request: SpeechRequest) {
        if (!producers.remove(request)) return
        val session = request.session
        session.audio.finish()
        request.platform?.let { tts ->
            main.post {
                tts.stop()
                tts.shutdown()
                if (session.tts === tts) session.tts = null
            }
        }
        main.post { if (session.cancelled.get()) releasePlayer(session) }
        request.finished()
    }

    private fun audioDuration(file: File, chunk: SpeechChunk, speed: Float): Long = try {
        val metadata = MediaMetadataRetriever()
        try {
            metadata.setDataSource(file.absolutePath)
            metadata.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull()
                ?: (chunk.text.length * 65 / speed).toLong().coerceAtLeast(1)
        } finally { metadata.release() }
    } catch (_: Exception) {
        (chunk.text.length * 65 / speed).toLong().coerceAtLeast(1)
    }

    fun pause() = onMain {
        if (closed) return@onMain
        upcoming.forEach { it.session.paused = true }
        current?.let {
            focusPaused = false
            it.paused = true
            pausePlayer(it)
            abandonFocus()
            listener.onStatus("Paused")
        }
    }

    fun resume() = onMain {
        if (closed) return@onMain
        upcoming.forEach { it.session.paused = false }
        wakeGeneration()
        current?.let {
            focusPaused = false
            it.paused = false
            try {
                startPlayer(it)
                listener.onStatus("Resumed")
            } catch (e: Exception) {
                stopOnMain(null)
                listener.onError(e.message ?: "Could not resume playback")
            }
        }
    }

    fun stop(preservePrepared: Boolean = false) = onMain {
        if (!closed) stopOnMain("Stopped", preservePrepared)
    }

    fun clearAudioCache() = onMain {
        if (closed) return@onMain
        stopOnMain(null)
        worker.execute {
            val ok = !cache.exists() || cache.deleteRecursively()
            main.post {
                if (!closed) {
                    if (ok) listener.onStatus("Audio cache cleared")
                    else listener.onError("Could not clear all cached audio")
                }
            }
        }
    }

    fun localModels(callback: (List<LocalModelInfo>) -> Unit) = onMain {
        if (closed) return@onMain
        catalog.execute {
            val snapshot = models.snapshot()
            main.post { if (!closed) callback(snapshot) }
        }
    }

    fun deleteLocalModels(voiceId: String? = null, callback: (String) -> Unit = {}) = onMain {
        if (closed) return@onMain
        stopOnMain(null)
        worker.execute {
            try {
                if (voiceId == null) models.delete() else models.delete(voiceId)
                main.post {
                    if (!closed) callback("Local model${if (voiceId == null) "s" else ""} deleted. Test or Read downloads it again.")
                }
            } catch (e: Exception) {
                main.post { if (!closed) callback(e.message ?: "Could not delete local models") }
            }
        }
    }

    override fun close() = onMain {
        if (closed) return@onMain
        closed = true
        stopOnMain(null)
        discovery.forEach { cancel(it) }
        discovery = emptyList()
        catalog.shutdownNow()
        worker.execute {
            closing = true
            cloud.shutdown()
            producers.filter { it !in generating }.toList().forEach(::finishProduction)
            finishCloseIfReady()
        }
        playback.shutdown()
    }

    private fun finishCloseIfReady() {
        if (!closing || generating.isNotEmpty() || worker.isShutdown) return
        models.release()
        cache.deleteRecursively()
        client.dispatcher.cancelAll()
        client.connectionPool.evictAll()
        client.dispatcher.executorService.shutdown()
        worker.shutdown()
    }

    private fun play(
        file: File, chunk: SpeechChunk, marks: List<SpeechMark>, session: SpeechSession,
        preparationTimeoutNanos: Long = TimeUnit.SECONDS.toNanos(30),
        startOffset: Int = chunk.start,
    ) {
        val complete = CountDownLatch(1)
        // Player readiness is cleared during release; preparation must stay latched for this clip.
        val prepared = AtomicBoolean(false)
        val preparedDeadline = AtomicLong(0)
        val error = AtomicReference<String>()
        main.post {
            if (!isCurrent(session) || session.seekOffset.get() >= 0) { complete.countDown(); return@post }
            try {
                val player = MediaPlayer()
                session.player = player
                session.playerReady = false
                session.interruptPlayback = {
                    if (session.player === player) releasePlayer(session)
                    complete.countDown()
                }
                player.setAudioAttributes(attributes)
                player.setOnErrorListener { _, what, extra ->
                    error.set("Audio playback failed ($what/$extra)")
                    if (session.player === player) releasePlayer(session)
                    complete.countDown()
                    true
                }
                player.setOnCompletionListener {
                    if (session.player === player) releasePlayer(session)
                    complete.countDown()
                }
                var mark = 0
                var announced = false
                val tick = object : Runnable {
                    override fun run() {
                        if (!isCurrent(session) || session.player !== player) return
                        if (session.playerReady && !session.paused && player.isPlaying) {
                            if (!announced) {
                                announced = true
                                listener.onStatus("Reading")
                                if (marks.isEmpty()) listener.onRange(maxOf(startOffset, chunk.start), chunk.end)
                            }
                            val position = player.currentPosition.toLong()
                            session.remainingMillis = (player.duration - position).coerceAtLeast(0)
                            while (mark < marks.size && marks[mark].millis <= position) {
                                val range = marks[mark++]
                                listener.onRange(range.start, range.end)
                            }
                        }
                        main.postDelayed(this, 40)
                    }
                }
                player.setOnPreparedListener {
                    prepared.set(true)
                    if (!isCurrent(session) || session.player !== player) {
                        if (session.player === player) releasePlayer(session)
                        complete.countDown()
                    }
                    else {
                        session.playerReady = true
                        fun start() {
                            if (session.paused) return
                            try { startPlayer(session) } catch (e: Exception) {
                                error.set(e.message ?: "Could not start playback")
                                releasePlayer(session)
                                complete.countDown()
                            }
                        }
                        val position = seekPosition(chunk, marks, startOffset, player.duration)
                        mark = marks.indexOfLast { it.millis <= position }.coerceAtLeast(0)
                        if (position > 0) {
                            session.playerSeeking = true
                            player.setOnSeekCompleteListener {
                                if (session.player === player && isCurrent(session)) {
                                    session.playerSeeking = false
                                    start()
                                }
                            }
                            player.seekTo(position, MediaPlayer.SEEK_CLOSEST)
                        } else start()
                        main.post(tick)
                    }
                }
                player.setDataSource(file.absolutePath)
                preparedDeadline.set(System.nanoTime() + preparationTimeoutNanos)
                player.prepareAsync()
            } catch (e: Exception) {
                error.set(e.message ?: "Could not prepare audio")
                releasePlayer(session)
                complete.countDown()
            }
        }
        // Paused playback has no deadline, preparation does.
        while (!complete.await(80, TimeUnit.MILLISECONDS)) {
            session.check()
            val deadline = preparedDeadline.get()
            if (!prepared.get() && complete.count != 0L && deadline != 0L && System.nanoTime() > deadline) {
                main.post { releasePlayer(session) }
                error("Audio playback preparation timed out")
            }
        }
        session.check()
        error.get()?.let { throw IllegalStateException(it) }
    }

    private fun startPlayer(session: SpeechSession) {
        if (!session.playerReady || session.playerSeeking || session.player == null || !isCurrent(session)) return
        if (!hasFocus) {
            focusRequested = true
            val granted = audio.requestAudioFocus(focus) == AudioManager.AUDIOFOCUS_REQUEST_GRANTED
            if (!granted) focusRequested = false
            check(granted) {
                "Audio focus unavailable; keep the app foreground and press Read"
            }
            hasFocus = true
        }
        session.player!!.start()
        session.remainingMillis = (session.player!!.duration - session.player!!.currentPosition).toLong()
        if (!session.startedPlayback && com.speakaloud.app.BuildConfig.DEBUG)
            Log.d("SpeakaloudTiming", "playback started")
        session.startedPlayback = true
    }

    private fun pausePlayer(session: SpeechSession) {
        if (session.playerReady) session.player?.let { if (it.isPlaying) it.pause() }
    }

    private fun releasePlayer(session: SpeechSession) {
        session.remainingMillis = 0
        session.playerReady = false
        session.playerSeeking = false
        session.interruptPlayback = null
        session.player?.release()
        session.player = null
    }

    private fun abandonFocus() {
        focusRequested = false
        audio.abandonAudioFocusRequest(focus)
        hasFocus = false
        focusPaused = false
    }

    private fun stopOnMain(message: String?, preservePrepared: Boolean = false) {
        if (!preservePrepared) discardUpcoming()
        current?.let(::cancel)
        current = null
        activeRequest = null
        updateGenerationOrder()
        wakeGeneration()
        abandonFocus()
        if (message != null && !closed) listener.onStatus(message)
    }

    private fun discardUpcoming() {
        upcoming.forEach(::discard)
        upcoming = emptyList()
    }

    private fun discard(request: SpeechRequest) {
        cancel(request.session)
        request.discardUnplayed()
    }

    private fun cancel(session: SpeechSession) {
        session.cancelNetwork()
        session.tts?.stop()
        releasePlayer(session)
    }

    private fun isCurrent(session: SpeechSession) = !closed && current === session && !session.cancelled.get()
    private fun status(session: SpeechSession, message: String) {
        main.post {
            if (isCurrent(session) && !session.startedPlayback && !session.paused) listener.onStatus(message)
        }
    }
    private fun onMain(block: () -> Unit) {
        if (Looper.myLooper() == Looper.getMainLooper()) block() else main.post(block)
    }

    private companion object {
        val cacheInitialization = Any()
        var cacheInitialized = false

        fun seekPosition(chunk: SpeechChunk, marks: List<SpeechMark>, offset: Int, duration: Int): Long {
            if (offset <= chunk.start) return 0
            val mark = marks.firstOrNull { it.end > offset } ?: marks.lastOrNull()
            return (mark?.millis ?: ((offset - chunk.start).toLong() * duration / chunk.text.length))
                .coerceIn(0, (duration - 1).coerceAtLeast(0).toLong())
        }
    }
}
