package com.speakaloud.app

import java.text.BreakIterator
import java.util.Locale

object ReadingText {
    fun paragraphStarts(text: String): List<Int> =
        Regex("(?m)^\\s*\\S").findAll(text).map { it.range.last }.toList()

    fun nextSentenceStart(text: String, offset: Int, locale: Locale): Int? {
        if (offset !in text.indices) return null
        val sentences = BreakIterator.getSentenceInstance(locale).apply { setText(text) }
        var next = sentences.following(offset)
        if (next == BreakIterator.DONE) return null
        while (next < text.length && text[next].isWhitespace()) next++
        return next.takeIf { it < text.length }
    }

    fun previousSentenceStart(text: String, offset: Int, locale: Locale): Int? {
        if (offset !in 0..text.length) return null
        val sentences = BreakIterator.getSentenceInstance(locale).apply { setText(text) }
        var boundary = sentences.first()
        var previous: Int? = null
        while (boundary != BreakIterator.DONE && boundary < text.length) {
            var start = boundary
            while (start < text.length && text[start].isWhitespace()) start++
            val end = sentences.next()
            if (start > offset) return previous
            if (end == BreakIterator.DONE || offset < end) return previous
            if (start < text.length) previous = start
            boundary = end
        }
        return previous
    }

    data class Chunk(val start: Int, val end: Int)
    data class Passage(val sourceIndex: Int, val start: Int, val source: String, val spoken: String) {
        val end: Int get() = start + spoken.length
    }

    data class Queue(val text: String, val passages: List<Passage>) {
        fun passageAt(offset: Int): Passage? {
            if (offset !in text.indices) return null
            val index = passages.binarySearchBy(offset) { it.start }
            val previous = if (index >= 0) index else -index - 2
            return passages.getOrNull(previous)?.takeIf { offset < it.end }
                ?: passages.getOrNull(previous + 1)
        }
    }

    fun queue(
        chunks: List<Chunk>, startIndex: Int, source: (Chunk) -> String, pronounce: (String) -> String,
    ): Queue {
        val text = StringBuilder()
        val passages = mutableListOf<Passage>()
        for (index in startIndex until chunks.size) {
            val original = source(chunks[index])
            val spoken = pronounce(original)
            if (spoken.isBlank()) continue
            if (text.isNotEmpty()) text.append(' ')
            passages += Passage(index, text.length, original, spoken)
            text.append(spoken)
        }
        return Queue(text.toString(), passages)
    }

    fun sourceRange(source: String, spoken: String, start: Int, end: Int): IntRange? {
        val normalized = StringBuilder()
        val offsets = mutableListOf<Int>()
        Regex("\\S+").findAll(source).forEach { word ->
            if (normalized.isNotEmpty()) {
                normalized.append(' ')
                offsets += word.range.first - 1
            }
            normalized.append(word.value)
            offsets += word.range.toList()
        }
        if (normalized.toString() != spoken || start < 0 || end <= start || end > offsets.size) return null
        return offsets[start]..offsets[end - 1]
    }

    fun chunks(text: String, start: Int = 0, limit: Int = 1800, locale: Locale = Locale.getDefault()): List<Chunk> {
        require(limit >= 2)
        val result = mutableListOf<Chunk>()
        val sentences = BreakIterator.getSentenceInstance(locale)
        sentences.setText(text)
        var cursor = start.coerceIn(0, text.length)
        while (cursor < text.length) {
            if (text[cursor].isWhitespace()) {
                cursor++
                continue
            }
            val maximum = (cursor + limit).coerceAtMost(text.length)
            var end = sentences.following(cursor)
            if (end == BreakIterator.DONE || end > maximum) {
                end = maximum
                if (end < text.length) {
                    val space = text.lastIndexOf(' ', end - 1)
                    if (space > cursor) end = space
                    if (end > cursor && text[end - 1].isHighSurrogate()) end--
                }
            }
            result += Chunk(cursor, end)
            cursor = end
        }
        return result
    }

    fun parseDictionary(value: String): List<Pair<String, String>> =
        value.lineSequence().filter { it.isNotBlank() }.map { line ->
            require('=' in line) { "Use one pronunciation per line: term = spoken words" }
            val (term, replacement) = line.split('=', limit = 2)
            require(term.trim().isNotEmpty()) { "A pronunciation term cannot be empty" }
            term.trim() to replacement.trim()
        }.toList()

    fun applyDictionary(text: String, rules: List<Pair<String, String>>): String {
        var spoken = text
        rules.forEach { (term, replacement) ->
            val regex = Regex("(?<![\\p{L}\\p{N}_])${Regex.escape(term)}(?![\\p{L}\\p{N}_])", RegexOption.IGNORE_CASE)
            spoken = regex.replace(spoken) { replacement }
        }
        return spoken.replace(Regex("\\s+"), " ").trim()
    }
}
