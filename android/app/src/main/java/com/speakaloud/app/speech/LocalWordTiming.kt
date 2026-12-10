package com.speakaloud.app.speech

import com.k2fsa.sherpa.onnx.ForcedAligner
import com.k2fsa.sherpa.onnx.ForcedAlignerConfig
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder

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
        session.check()
        require(sampleRate > 0 && samples.isNotEmpty()) { "No audio to align" }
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
            session.check()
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
            session.check()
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

    companion object {
        internal data class WaveSamples(val samples: FloatArray, val sampleRate: Int)

        // Android engines can return PCM8, PCM16 or float, with extra RIFF chunks and channels.
        // Decode in bounded blocks, downmixing channels without changing the audio timebase.
        fun readWave(file: File, session: SpeechSession): WaveSamples {
            session.check()
            return RandomAccessFile(file, "r").use { input ->
                fun tag(): String = ByteArray(4).also { input.readFully(it) }.toString(Charsets.US_ASCII)
                fun uint(): Long = Integer.reverseBytes(input.readInt()).toLong() and 0xffffffffL
                fun ushort(): Int = java.lang.Short.reverseBytes(input.readShort()).toInt() and 0xffff
                check(tag() == "RIFF") { "Android speech audio is not RIFF WAV" }
                val riffEnd = uint() + 8
                check(riffEnd in 12..input.length() && tag() == "WAVE") { "Invalid Android speech WAV" }
                var format = 0
                var channels = 0
                var rate = 0
                var block = 0
                var bits = 0
                var dataOffset = 0L
                var dataSize = 0L
                while (input.filePointer + 8 <= riffEnd) {
                    session.check()
                    val id = tag()
                    val size = uint()
                    val start = input.filePointer
                    check(size <= riffEnd - start) { "Truncated Android speech WAV" }
                    when (id) {
                        "fmt " -> {
                            check(size >= 16) { "Invalid WAV format" }
                            format = ushort()
                            channels = ushort()
                            val sampleRate = uint()
                            check(sampleRate in 1..192000) { "Invalid WAV sample rate" }
                            rate = sampleRate.toInt()
                            uint() // byte rate
                            block = ushort()
                            bits = ushort()
                            if (format == 0xfffe && size >= 40) {
                                input.seek(start + 24)
                                format = ushort()
                            }
                        }
                        "data" -> if (dataOffset == 0L) {
                            dataOffset = start
                            dataSize = size
                        }
                    }
                    input.seek(start + size + size % 2)
                }
                check(channels in 1..8 &&
                    ((format == 1 && bits in listOf(8, 16, 24, 32)) || (format == 3 && bits == 32)) &&
                    block == channels * (bits / 8)) { "Unsupported Android speech WAV encoding" }
                check(rate > 0 && dataOffset > 0 && dataSize > 0 && dataSize % block == 0L &&
                    dataSize / block <= Int.MAX_VALUE) { "Invalid Android speech WAV samples" }
                val samples = FloatArray((dataSize / block).toInt())
                val buffer = ByteBuffer.allocate(block * 2048).order(ByteOrder.LITTLE_ENDIAN)
                input.seek(dataOffset)
                var offset = 0
                while (offset < samples.size) {
                    session.check()
                    val count = minOf(2048, samples.size - offset)
                    input.readFully(buffer.array(), 0, count * block)
                    buffer.rewind()
                    repeat(count) {
                        var sum = 0f
                        repeat(channels) {
                            sum += when {
                                format == 3 -> buffer.float.also {
                                    check(it.isFinite()) { "Invalid float WAV sample" }
                                }
                                bits == 8 -> ((buffer.get().toInt() and 0xff) - 128) / 128f
                                bits == 16 -> buffer.short / 32768f
                                bits == 24 -> {
                                    val low = buffer.get().toInt() and 0xff
                                    val mid = buffer.get().toInt() and 0xff
                                    val high = buffer.get().toInt()
                                    ((high shl 16) or (mid shl 8) or low) / 8388608f
                                }
                                else -> buffer.int / 2147483648f
                            }
                        }
                        samples[offset++] = sum / channels
                    }
                }
                session.check()
                WaveSamples(samples, rate)
            }
        }
    }
}
