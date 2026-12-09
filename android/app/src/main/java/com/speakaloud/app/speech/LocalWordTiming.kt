package com.speakaloud.app.speech

import com.k2fsa.sherpa.onnx.ForcedAligner
import com.k2fsa.sherpa.onnx.ForcedAlignerConfig
import java.io.File

internal class LocalWordTiming {
    private var native: ForcedAligner? = null
    private var directory: File? = null
    private var phones = emptyList<String>()

    fun prepare(model: File) {
        if (native != null && directory == model) return
        release()
        native = ForcedAligner(config = ForcedAlignerConfig(
            modelDir = model.absolutePath, lexicon = File(model, "lexicon.txt").absolutePath))
        phones = File(model, "phones.txt").useLines { lines ->
            lines.map { it.substringBefore('\t').substringBefore(' ') }
                .filter { it != "<eps>" && it != "sil" && it != "spn" }
                .sortedByDescending { it.length }.toList()
        }
        directory = model
    }

    fun marks(
        samples: FloatArray, sampleRate: Int, chunk: SpeechChunk, session: SpeechSession,
        phonemize: (String) -> Array<IntArray>,
    ): List<SpeechMark> {
        val words = WordTiming.words(chunk)
        if (words.isEmpty()) return emptyList()
        val duration = samples.size.toFloat() / sampleRate
        fun align(aligner: ForcedAligner, text: String): List<SpeechMark> {
            session.check()
            val stream = aligner.createStream()
            return try {
                stream.acceptWaveform(samples, sampleRate)
                val result = aligner.compute(stream, text)
                session.check()
                val intervals = result.tiers.firstOrNull { it.name == "words" }?.intervals
                    .orEmpty().filter { it.text.isNotBlank() }
                WordTiming.marks(words, intervals.map { WordTiming.Interval(it.start, it.end) }, duration)
            } catch (error: java.util.concurrent.CancellationException) {
                throw error
            } catch (_: RuntimeException) {
                session.check()
                emptyList()
            } finally { stream.release() }
        }
        val aligned = align(checkNotNull(native), words.joinToString(" ") { it.text })
        if (aligned.isNotEmpty()) return aligned

        // Supply real G2P pronunciations when every word is OOV (names, numbers, symbols).
        val pronunciations = words.map { word ->
            val spoken = when (word.text) {
                "%" -> "percent"; "+" -> "plus"; "&" -> "and"; "@" -> "at"; "$" -> "dollar"
                else -> word.text
            }
            WordTiming.phones(phonemize(spoken).flatMap { it.toList() }.toIntArray(), phones)
        }
        val lexicon = File.createTempFile("alignment-", ".txt", checkNotNull(directory).parentFile)
        val keys = words.indices.map { "word" + "a".repeat(it + 1) }
        try {
            lexicon.bufferedWriter().use { out ->
                pronunciations.forEachIndexed { index, pronunciation ->
                    out.append(keys[index]).append(' ').append(pronunciation.joinToString(" ")).append('\n')
                }
            }
            val custom = ForcedAligner(config = ForcedAlignerConfig(
                modelDir = checkNotNull(directory).absolutePath, lexicon = lexicon.absolutePath))
            val retried = try {
                align(custom, keys.joinToString(" "))
            } finally { custom.release() }
            if (retried.isNotEmpty()) return retried
        } finally { lexicon.delete() }

        // Keep word progress for very short audio that the acoustic model cannot resolve.
        val total = pronunciations.sumOf { it.size }.coerceAtLeast(1)
        var before = 0
        return words.mapIndexed { index, word ->
            SpeechMark((duration * 1000 * before / total).toLong(), word.start, word.end)
                .also { before += pronunciations[index].size }
        }
    }

    fun release() {
        native?.release()
        native = null
        directory = null
        phones = emptyList()
    }
}
