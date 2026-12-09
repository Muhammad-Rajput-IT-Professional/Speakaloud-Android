package com.speakaloud.app

import java.util.Locale

class PdfSpeechText private constructor(
    val text: String,
    private val starts: IntArray,
    private val ends: IntArray,
) {
    fun chunks(sourceStart: Int = 0, locale: Locale = Locale.getDefault()): List<ReadingText.Chunk> {
        val first = ends.indexOfFirst { it > sourceStart }
        if (first < 0) return emptyList()
        return ReadingText.chunks(text, first, locale = locale).map {
            ReadingText.Chunk(starts[it.start], ends[it.end - 1])
        }
    }

    fun withinSource(start: Int, end: Int): PdfSpeechText {
        val first = ends.indexOfFirst { it > start }
        if (first < 0) return EMPTY
        var last = first
        while (last < starts.size && starts[last] < end) last++
        return PdfSpeechText(text.substring(first, last), starts.copyOfRange(first, last), ends.copyOfRange(first, last))
    }

    fun sourceRanges(start: Int = 0, end: Int = text.length): List<IntRange> {
        val ranges = mutableListOf<IntRange>()
        for (i in start until end) {
            if (ends[i] <= starts[i]) continue
            val previous = ranges.lastOrNull()
            if (previous != null && starts[i] <= previous.last + 1) {
                ranges[ranges.lastIndex] = previous.first until maxOf(previous.last + 1, ends[i])
            } else ranges += starts[i] until ends[i]
        }
        return ranges
    }

    companion object {
        val EMPTY = PdfSpeechText("", intArrayOf(), intArrayOf())

        fun prepare(page: PdfPageText, languageTag: String?): PdfSpeechText {
            val english = languageTag?.substringBefore('-')?.substringBefore('_').equals("en", true)
            val excluded = BooleanArray(page.text.length)
            if (english) page.englishExcludedRanges.forEach { range ->
                for (i in range) if (i in excluded.indices) excluded[i] = true
            }
            val text = StringBuilder()
            val starts = mutableListOf<Int>()
            val ends = mutableListOf<Int>()
            var space = false
            var lineBreak = false
            var removed = false
            var index = 0
            while (index < page.text.length) {
                val cp = page.text.codePointAt(index)
                val count = Character.charCount(cp)
                val type = Character.getType(cp)
                when {
                    excluded[index] || english && isArabic(cp) -> { space = true; removed = true }
                    cp == 0xAD || type == Character.FORMAT.toInt() -> Unit
                    Character.isWhitespace(cp) || Character.isSpaceChar(cp) -> {
                        space = true
                        lineBreak = lineBreak || cp == 10 || cp == 13
                    }
                    type == Character.CONTROL.toInt() || type == Character.PRIVATE_USE.toInt() ||
                        type == Character.UNASSIGNED.toInt() || cp == 0xFFFD -> { space = true; removed = true }
                    else -> {
                        val wrappedHyphen = lineBreak && !removed && text.length >= 2 && text.last() == '-' &&
                            text[text.length - 2].isLetter() && Character.isLetter(cp)
                        if (space && text.isNotEmpty() && !wrappedHyphen) {
                            text.append(' ')
                            starts += ends.last()
                            ends += ends.last()
                        }
                        for (j in 0 until count) {
                            text.append(page.text[index + j])
                            starts += index + j
                            ends += index + j + 1
                        }
                        space = false
                        lineBreak = false
                        removed = false
                    }
                }
                index += count
            }
            return PdfSpeechText(text.toString(), starts.toIntArray(), ends.toIntArray())
        }

        internal fun isArabic(cp: Int): Boolean = Character.UnicodeScript.of(cp) == Character.UnicodeScript.ARABIC ||
            cp in 0x0600..0x06FF || cp in 0x0750..0x077F || cp in 0x08A0..0x08FF ||
            cp in 0xFB50..0xFDFF || cp in 0xFE70..0xFEFF
    }
}
