package com.speakaloud.app.speech

import android.content.Context
import com.k2fsa.sherpa.onnx.OfflineTts
import com.k2fsa.sherpa.onnx.OfflineTtsConfig
import com.k2fsa.sherpa.onnx.OfflineTtsKokoroModelConfig
import com.k2fsa.sherpa.onnx.OfflineTtsModelConfig
import com.k2fsa.sherpa.onnx.OfflineTtsVitsModelConfig
import okhttp3.OkHttpClient
import okhttp3.Request
import org.apache.commons.compress.archivers.tar.TarArchiveInputStream
import org.apache.commons.compress.compressors.bzip2.BZip2CompressorInputStream
import java.io.File
import java.io.FileOutputStream
import java.security.MessageDigest
import java.util.Locale

internal data class LocalVoice(val choice: VoiceChoice, val model: ModelAsset, val sid: Int = 0) {
    val phonemizerLanguage: String
        // eSpeak's British voice is named "en"; "en-gb" is a language alias, not SetVoiceByName's name.
        get() = if ((choice.engine == "kokoro" && sid >= 7) || "en_GB-" in model.name) "en" else "en-us"
}
internal data class ModelAsset(
    val name: String, val size: Long, val sha256: String, val release: String = "tts-models",
)

internal class LocalModels(context: Context, private val client: OkHttpClient) {
    private val root = File(context.noBackupFilesDir, "speech-models")
    private val assets = context.assets
    private val phonemizer = LocalPhonemizer(context.assets)
    private var native: OfflineTts? = null
    private var loaded: ModelAsset? = null
    private var phonemeData: File? = null
    private val timing = LocalWordTiming()
    private var timingReady = false

    fun prepare(voice: LocalVoice, session: SpeechSession, status: (String) -> Unit): OfflineTts {
        session.check()
        if (loaded == voice.model && native != null) return native!!
        releaseVoice()
        check(root.isDirectory || root.mkdirs()) { "Cannot create local model directory" }
        // Retire the earlier finite-dictionary frontend: it could omit unfamiliar words/numbers.
        listOf("lexicon-en-us.txt", "lexicon-en-us-kokoro-codepoints-v1.txt").forEach {
            File(root, it).delete()
        }
        phonemeData = phonemizer.prepare(root, session, status)
        val directory = install(voice.model, session, status)
        val modelFile = directory.listFiles()!!.single { it.extension == "onnx" }
        val tokens = File(directory, "tokens.txt").absolutePath
        val threads = Runtime.getRuntime().availableProcessors().coerceIn(1, 2)
        val config = if (voice.choice.engine == "kokoro") {
            OfflineTtsModelConfig(
                kokoro = OfflineTtsKokoroModelConfig(
                    model = modelFile.absolutePath,
                    voices = File(directory, "voices.bin").absolutePath,
                    tokens = tokens,
                    lang = voice.phonemizerLanguage,
                ),
                numThreads = threads,
            )
        } else {
            OfflineTtsModelConfig(
                vits = OfflineTtsVitsModelConfig(
                    model = modelFile.absolutePath, tokens = tokens,
                ),
                numThreads = threads,
            )
        }
        status("Loading ${voice.choice.label} locally…")
        session.check()
        return OfflineTts(config = OfflineTtsConfig(model = config)).also {
            native = it
            loaded = voice.model
            check(voice.sid < it.numSpeakers().coerceAtLeast(1)) { "Model does not contain selected voice" }
            session.check()
            status("${voice.choice.label} ready — offline")
        }
    }
    fun release() {
        releaseVoice()
        timing.release()
        timingReady = false
    }

    private fun releaseVoice() {
        native?.release()
        native = null
        loaded = null
        phonemeData = null
    }

    fun delete() {
        release()
        LocalPhonemizer.exclusive {
            check(!root.exists() || root.deleteRecursively()) { "Could not delete all local models" }
        }
    }

    fun snapshot(): List<LocalModelInfo> = voices.groupBy { it.model }.map { (asset, members) ->
        val directory = File(root, asset.name.removeSuffix(".tar.bz2"))
        val installed = runCatching {
            File(directory, ".complete").takeIf { it.isFile }?.useLines { it.firstOrNull() } == asset.sha256
        }.getOrDefault(false)
        LocalModelInfo(asset.name, asset.size, members.map { it.choice.id }.toSet(), installed)
    }

    fun delete(voiceId: String) {
        val asset = voices.firstOrNull { it.choice.id == voiceId }?.model ?: error("Unknown local voice")
        if (loaded == asset) releaseVoice()
        val id = asset.name.removeSuffix(".tar.bz2")
        listOf(id, "$id.staging", "${asset.name}.download", "${asset.name}.download.part").forEach {
            val file = File(root, it)
            check(!file.exists() || file.deleteRecursively()) { "Could not delete ${asset.name}" }
        }
    }

    fun phonemes(text: String, voice: LocalVoice, session: SpeechSession): Array<IntArray> =
        LocalPhonemizer.phonemize(checkNotNull(phonemeData), text, voice.phonemizerLanguage, session)

    fun wordMarks(
        samples: FloatArray, sampleRate: Int, chunk: SpeechChunk, voice: LocalVoice,
        session: SpeechSession, status: (String) -> Unit,
    ): List<SpeechMark> {
        prepareTiming(session, status)
        return timing.marks(samples, sampleRate, chunk, session) { phonemes(it, voice, session) }
    }

    // Called on the same single synthesis worker as Piper/Kokoro, never the cloud/playback pools.
    fun wordMarks(
        wav: File, chunk: SpeechChunk, languageTag: String, session: SpeechSession,
        status: (String) -> Unit,
    ): List<SpeechMark> {
        val audio = LocalWordTiming.readWave(wav, session)
        prepareTiming(session, status)
        val language = languageTag.lowercase(Locale.ROOT).let {
            when {
                it == "en-gb" || it.startsWith("en-gb-") -> "en"
                it.startsWith("en") -> "en-us"
                else -> it.substringBefore('-')
            }
        }
        return timing.marks(audio.samples, audio.sampleRate, chunk, session) { text ->
            if (phonemeData == null) phonemeData = phonemizer.prepare(root, session, status)
            LocalPhonemizer.phonemize(checkNotNull(phonemeData), text, language, session)
        }
    }

    private fun prepareTiming(session: SpeechSession, status: (String) -> Unit) {
        session.check()
        check(root.isDirectory || root.mkdirs()) { "Cannot create local model directory" }
        if (!timingReady) {
            status("Installing bundled offline word-highlighting data…")
            timing.prepare(install(ALIGNMENT, session, status))
            timingReady = true
        }
        session.check()
    }

    private fun install(asset: ModelAsset, session: SpeechSession, status: (String) -> Unit): File {
        val id = asset.name.removeSuffix(".tar.bz2")
        val target = File(root, id)
        status("Validating $id…")
        if (validInstall(target, asset, session)) return target
        check(!target.exists() || target.deleteRecursively()) { "Cannot replace damaged model" }
        val archive = File(root, "${asset.name}.download")
        val staging = File(root, "$id.staging")
        try {
            check(!staging.exists() || staging.deleteRecursively()) { "Cannot clean incomplete installation" }
            download(asset, archive, session, status)
            check(staging.mkdirs()) { "Cannot create model staging directory" }
            status("Extracting $id — not installed yet…")
            var total = 0L
            var entries = 0
            val manifest = StringBuilder(asset.sha256).append('\n')
            BZip2CompressorInputStream(archive.inputStream().buffered()).use { bz ->
                TarArchiveInputStream(bz).use { tar ->
                    while (true) {
                        session.check()
                        val entry = tar.nextEntry ?: break
                        check(++entries <= 10000) { "Too many archive entries" }
                        check(entry.name.startsWith("$id/") || entry.name.trimEnd('/') == id) {
                            "Unexpected model archive root"
                        }
                        check(entry.isDirectory || entry.isFile) { "Unsupported archive entry" }
                        val relative = entry.name.removePrefix(id).trimStart('/')
                        val file = safeChild(staging, relative)
                        if (entry.isDirectory) {
                            check(file.isDirectory || file.mkdirs()) { "Cannot create model subdirectory" }
                        } else {
                            check(entry.size >= 0 && entry.size <= 900_000_000L) { "Invalid model file size" }
                            total += entry.size
                            check(total <= 1_500_000_000L) { "Model archive exceeds extraction limit" }
                            check(file.parentFile!!.isDirectory || file.parentFile!!.mkdirs())
                            val digest = MessageDigest.getInstance("SHA-256")
                            var written = 0L
                            FileOutputStream(file).use { out ->
                                val buffer = ByteArray(64 * 1024)
                                while (true) {
                                    session.check()
                                    val n = tar.read(buffer)
                                    if (n < 0) break
                                    out.write(buffer, 0, n)
                                    digest.update(buffer, 0, n)
                                    written += n
                                }
                                out.fd.sync()
                            }
                            check(written == entry.size) { "Truncated model file" }
                            check('\t' !in relative && '\n' !in relative && '\r' !in relative)
                            manifest.append(relative).append('\t').append(written).append('\t')
                                .append(digest.digest().hex()).append('\n')
                        }
                    }
                }
            }
            validateContents(staging, asset)
            session.check()
            FileOutputStream(File(staging, ".complete")).use {
                it.write(manifest.toString().toByteArray(Charsets.UTF_8))
                it.fd.sync()
            }
            check(staging.renameTo(target)) { "Cannot atomically install model" }
            status("$id installed and SHA-256 verified")
            return target
        } finally {
            archive.delete()
            staging.deleteRecursively()
        }
    }

    private fun validInstall(dir: File, asset: ModelAsset, session: SpeechSession): Boolean {
        val marker = File(dir, ".complete")
        if (!marker.isFile || marker.length() > 4_000_000) return false
        return try {
            val lines = marker.readLines()
            val actualFiles = dir.walkTopDown().filter { it.isFile && it != marker }
                .map { it.relativeTo(dir).invariantSeparatorsPath }.toSet()
            val records = ModelManifest.parse(lines, asset.sha256, actualFiles) ?: return false
            for (record in records) {
                session.check()
                val file = safeChild(dir, record.path)
                if (!file.isFile || file.length() != record.size ||
                    hash(file, session) != record.sha256
                ) return false
            }
            validateContents(dir, asset)
            true
        } catch (e: java.util.concurrent.CancellationException) {
            throw e
        } catch (_: Exception) {
            false
        }
    }

    private fun validateContents(dir: File, asset: ModelAsset) {
        if (asset == ALIGNMENT) {
            listOf("meta.json", "final.alimdl", "tree", "lda.mat", "phones.txt", "lexicon.txt").forEach {
                check(File(dir, it).length() > 0) { "Word alignment data missing: $it" }
            }
            return
        }
        val onnx = dir.listFiles()?.filter { it.extension == "onnx" }.orEmpty()
        check(onnx.size == 1 && onnx.single().length() > 1_000_000) { "Model ONNX file missing" }
        check(File(dir, "tokens.txt").length() > 10) { "Model tokens missing" }
        if (asset == KOKORO) check(File(dir, "voices.bin").length() > 1_000_000) {
            "Kokoro speaker embeddings missing"
        }
    }

    private fun download(
        asset: ModelAsset, destination: File, session: SpeechSession, status: (String) -> Unit,
    ) {
        val part = File(destination.parentFile, "${destination.name}.part")
        session.check()
        if (asset == ALIGNMENT) {
            try {
                assets.open(asset.name).use { input ->
                    FileOutputStream(part).use { output ->
                        val buffer = ByteArray(64 * 1024)
                        while (true) {
                            session.check()
                            val count = input.read(buffer)
                            if (count < 0) break
                            output.write(buffer, 0, count)
                        }
                        output.fd.sync()
                    }
                }
                check(part.length() == asset.size && hash(part, session) == asset.sha256) {
                    "Bundled word-highlighting data failed integrity verification; reinstall the app"
                }
                check(!destination.exists() || destination.delete())
                check(part.renameTo(destination)) { "Cannot prepare bundled word-highlighting data" }
            } finally { part.delete() }
            return
        }
        val call = client.newCall(Request.Builder().url("$BASE/${asset.release}/${asset.name}").build())
        session.call = call
        try {
            if (session.cancelled.get()) call.cancel()
            session.check()
            call.execute().use { response ->
                check(response.isSuccessful) { "Model download failed: HTTP ${response.code}" }
                val body = checkNotNull(response.body) { "Model download returned no data" }
                val length = body.contentLength()
                check(length == -1L || length == asset.size) { "Unexpected model download size" }
                var count = 0L
                var lastPercent = -1
                val digest = MessageDigest.getInstance("SHA-256")
                body.byteStream().use { input ->
                    FileOutputStream(part).use { output ->
                        val buffer = ByteArray(64 * 1024)
                        while (true) {
                            session.check()
                            val n = input.read(buffer)
                            if (n < 0) break
                            count += n
                            check(count <= asset.size) { "Model download larger than expected" }
                            output.write(buffer, 0, n)
                            digest.update(buffer, 0, n)
                            val percent = (count * 100 / asset.size).toInt()
                            if (percent != lastPercent) {
                                lastPercent = percent
                                status("Downloading ${asset.name}: $percent% (${count / 1_048_576}/${asset.size / 1_048_576} MiB)")
                            }
                        }
                        output.fd.sync()
                    }
                }
                check(count == asset.size && digest.digest().hex() == asset.sha256) {
                    "Model download failed SHA-256/size verification; press Read to retry"
                }
            }
            session.check()
            check(!destination.exists() || destination.delete()) { "Cannot replace model download" }
            check(part.renameTo(destination)) { "Cannot atomically complete model download" }
        } finally {
            session.call = null
            part.delete()
        }
    }

    companion object {
        private const val BASE = "https://github.com/k2-fsa/sherpa-onnx/releases/download"
        private val ALIGNMENT = ModelAsset("english-mfa-v3.0.0.tar.bz2", 48529641,
            "5c9b19a3011306f58838186eae97fdb73b7af562c1a83dae403bffe9aa789a99", "fa-models")
        private val KOKORO = ModelAsset("kokoro-en-v0_19.tar.bz2", 319625534,
            "912804855a04745fa77a30be545b3f9a5d15c4d66db00b88cbcd4921df605ac7")
        val voices: List<LocalVoice> = buildList {
            listOf("Bella" to 1, "Sarah" to 3, "Adam" to 5, "Michael" to 6,
                "Emma" to 7, "Isabella" to 8, "George" to 9, "Lewis" to 10).forEach { (name, sid) ->
                add(LocalVoice(VoiceChoice("kokoro:$sid", name, "kokoro",
                    languageTag = if (sid >= 7) "en-GB" else "en-US",
                    gender = if (sid in listOf(1, 3, 7, 8)) VoiceGender.FEMALE else VoiceGender.MALE),
                    KOKORO, sid))
            }
            fun piper(name: String, model: String, size: Long, sha: String, gender: VoiceGender) {
                add(LocalVoice(VoiceChoice("piper:$model",
                    "$name · ${if (model.endsWith("-low")) "Low" else "Medium"} · Compact INT8", "piper",
                    languageTag = model.substringBefore('-').replace('_', '-'), gender = gender),
                    ModelAsset("vits-piper-$model-int8.tar.bz2", size, sha)))
            }
            piper("Lessac", "en_US-lessac-medium", 20969179,
                "f1c6d0295cf16087b05f80fdca5b44daca5cd78e2c425d419a42ba34929805f9", VoiceGender.FEMALE)
            piper("Ryan", "en_US-ryan-medium", 21083446,
                "376eb489d42e98cb49f0e13a633e8d88580bd247ed8aacc298a733210404f771", VoiceGender.MALE)
            piper("Amy", "en_US-amy-medium", 21028122,
                "bd23c0aa629eb3719448582f45ede49e8fa6a679061fed5eab16a6a6fd8e7e82", VoiceGender.FEMALE)
            piper("Danny", "en_US-danny-low", 21184916,
                "002a0079a1059a97b067927c4d79ad2ad14c33d7260eeb6d78fb5b7b32986a95", VoiceGender.MALE)
            piper("Alan", "en_GB-alan-medium", 21103831,
                "f0b2526c9600657141ccbbe412f6159dceedab5bab4ba4e8857d9443acb50de4", VoiceGender.MALE)
            piper("Alba", "en_GB-alba-medium", 21104326,
                "f7581d123ae977f64f3032bb247d4deeac8440e881d918d36fdd36d8f1030fb7", VoiceGender.FEMALE)
            addAll(PiperCatalog.voices)
        }

        private fun safeChild(root: File, relative: String): File {
            check(!relative.contains('\\') && !relative.startsWith('/') &&
                relative.split('/').none { it == ".." }) { "Unsafe model archive path" }
            val file = File(root, relative)
            check(file.canonicalPath == root.canonicalPath ||
                file.canonicalPath.startsWith(root.canonicalPath + File.separator)) {
                "Model archive escapes installation directory"
            }
            return file
        }

        private fun hash(file: File, session: SpeechSession): String {
            val digest = MessageDigest.getInstance("SHA-256")
            file.inputStream().buffered().use { input ->
                val buffer = ByteArray(64 * 1024)
                while (true) {
                    session.check()
                    val n = input.read(buffer)
                    if (n < 0) break
                    digest.update(buffer, 0, n)
                }
            }
            return digest.digest().hex()
        }
    }
}
