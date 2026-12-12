package com.speakaloud.app

import java.util.Locale
import java.text.Normalizer

class PdfSpeechText private constructor(
    val text: String,
    private val starts: IntArray,
    private val ends: IntArray,
) {
    fun offsetAt(sourceOffset: Int): Int = ends.indexOfFirst { it > sourceOffset }
        .let { if (it < 0) text.length else it }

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
                var count = Character.charCount(cp)
                val type = Character.getType(cp)
                val latin = english && Character.UnicodeScript.of(cp) == Character.UnicodeScript.LATIN
                if (latin) {
                    while (index + count < page.text.length && !excluded[index + count]) {
                        val next = page.text.codePointAt(index + count)
                        if (!isMark(next) || isArabic(next)) break
                        count += Character.charCount(next)
                    }
                }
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
                        val spoken = page.text.substring(index, index + count)
                            .let { if (latin) foldLatin(it) else it }
                        for (j in spoken.indices) {
                            text.append(spoken[j])
                            starts += if (latin) index else index + j
                            ends += if (latin) index + count else index + j + 1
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

        private fun isMark(cp: Int) = when (Character.getType(cp)) {
            Character.NON_SPACING_MARK.toInt(), Character.COMBINING_SPACING_MARK.toInt(),
            Character.ENCLOSING_MARK.toInt() -> true
            else -> false
        }

        private fun foldLatin(value: String): String = buildString {
            Normalizer.normalize(value, Normalizer.Form.NFKD).codePoints().forEach { cp ->
                if (!isMark(cp)) append(when (cp) {
                    0x00C6 -> "AE"; 0x00E6 -> "ae"; 0x0152 -> "OE"; 0x0153 -> "oe"
                    0x00D8 -> "O"; 0x00F8 -> "o"; 0x0141 -> "L"; 0x0142 -> "l"
                    0x0110, 0x00D0 -> "D"; 0x0111, 0x00F0 -> "d"
                    0x0126 -> "H"; 0x0127 -> "h"; 0x0131 -> "i"
                    0x00DE -> "TH"; 0x00FE -> "th"; 0x00DF -> "ss"; 0x1E9E -> "SS"
                    0x014A -> "NG"; 0x014B -> "ng"
                    else -> String(Character.toChars(cp))
                })
            }
        }
    }
}
