package com.speakaloud.app.speech

import java.text.BreakIterator
import java.util.Locale

internal data class SpeechChunk(val text: String, val start: Int) {
    val end: Int get() = start + text.length
}

internal data class SpeechMark(val millis: Long, val start: Int, val end: Int)

internal object SpeechText {
    fun chunksForEngine(text: String, engine: String): List<SpeechChunk> {
        val sentences = BreakIterator.getSentenceInstance(Locale.ROOT).apply { setText(text) }
        val local = engine == "kokoro" || engine == "piper"
        val limit = if (local) 320 else 1800
        return split(text, limit, if (local && text.length > limit) 96 else limit) { start, maximum ->
            if (local && start == 0 && text.length > limit) {
                sentences.following(start).takeIf { it != BreakIterator.DONE && it <= maximum }
            } else if (engine == "edge" || local) {
                if (maximum < text.length) sentences.preceding(maximum + 1)
                    .takeIf { it >= start + limit / 2 } else null
            } else {
                // Installed engines may not return word timings.
                sentences.following(start).takeIf { it != BreakIterator.DONE && it <= maximum }
            }
        }
    }

    // Keep requests small, including XML escaping expansion and UTF-8 encoding.
    fun chunks(text: String, limit: Int = 320): List<SpeechChunk> = split(text, limit)

    private fun split(
        text: String, limit: Int, firstLimit: Int = limit, sentenceEnd: ((Int, Int) -> Int?)? = null,
    ): List<SpeechChunk> {
        require(limit >= 2)
        val result = mutableListOf<SpeechChunk>()
        var start = 0
        while (start < text.length) {
            var end = minOf(start + if (start == 0) firstLimit else limit, text.length)
            val sentence = if (end < text.length || sentenceEnd != null) sentenceEnd?.invoke(start, end) else null
            if (sentence != null && sentence in start + 1..end) end = sentence
            else if (end < text.length) {
                if (Character.isHighSurrogate(text[end - 1])) end--
                val boundary = (end - 1 downTo start + (end - start) / 2)
                    .firstOrNull { text[it].isWhitespace() || text[it] in ".!?;:" }
                if (boundary != null) end = boundary + 1
            }

            if (text.substring(start, end).isNotBlank()) {
                result += SpeechChunk(text.substring(start, end), start)
            }
            start = end
        }
        return result
    }

    fun xml(text: String): String = buildString {
        text.codePoints().forEach { cp ->
            when (cp) {
                38 -> append("&amp;")
                60 -> append("&lt;")
                62 -> append("&gt;")
                34 -> append("&quot;")
                39 -> append("&apos;")
                else -> if (cp == 9 || cp == 10 || cp == 13 ||
                    cp in 0x20..0xD7FF || cp in 0xE000..0xFFFD || cp in 0x10000..0x10FFFF
                ) appendCodePoint(cp) else append(' ')
            }
        }
    }

}
