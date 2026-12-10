package com.speakaloud.app.speech

import java.util.Locale

internal object WordTiming {
    data class Word(val text: String, val start: Int, val end: Int)
    data class Interval(val start: Float, val end: Float)
    private val pattern = Regex("""[\p{L}\p{N}][\p{L}\p{M}\p{N}]*(?:(?:['’ʼ-][\p{L}\p{M}\p{N}]+)|(?:[.,]\p{N}+))*|[%+&@$]""")

    fun words(chunk: SpeechChunk): List<Word> = pattern.findAll(chunk.text).map {
        Word(it.value.lowercase(Locale.ROOT).replace('’', '\'').replace('ʼ', '\''),
            chunk.start + it.range.first, chunk.start + it.range.last + 1)
    }.toList()

    fun isWordLevel(chunk: SpeechChunk, marks: List<SpeechMark>): Boolean {
        val words = words(chunk)
        if (marks.size != words.size) return false
        if (marks.zipWithNext().any { (a, b) -> a.millis >= b.millis || a.end > b.start }) return false
        return words.zip(marks).all { (word, mark) ->
            mark.millis >= 0 && mark.start >= chunk.start && mark.end <= chunk.start + chunk.text.length &&
                mark.start <= word.start && mark.end >= word.end
        }
    }

    fun marks(words: List<Word>, times: List<Interval>, duration: Float): List<SpeechMark> {
        if (words.size != times.size || times.any {
                !it.start.isFinite() || !it.end.isFinite() || it.start < 0 || it.end < it.start ||
                    it.end > duration + 0.1f
            } || times.zipWithNext().any { (a, b) -> a.start > b.start }) return emptyList()
        return words.zip(times).map { (word, time) ->
            SpeechMark((time.start * 1000).toLong(), word.start, word.end)
        }
    }

    fun phones(codepoints: IntArray, inventory: List<String>): List<String> {
        val text = String(codepoints, 0, codepoints.size).replace("ˈ", "").replace("ˌ", "")
            .replace("\u0361", "").replace("\u035c", "")
            .replace("aɪ", "aj").replace("aʊ", "aw").replace("ɔɪ", "ɔj")
            .replace("eɪ", "ej").replace("oʊ", "ow").replace("əʊ", "əw")
            .replace('g', 'ɡ')
        val result = mutableListOf<String>()
        var offset = 0
        while (offset < text.length) {
            val phone = inventory.firstOrNull { text.startsWith(it, offset) }
            if (phone != null) {
                result += phone
                offset += phone.length
            } else offset += Character.charCount(text.codePointAt(offset))
        }
        return result.ifEmpty { listOf("spn") }
    }
}
