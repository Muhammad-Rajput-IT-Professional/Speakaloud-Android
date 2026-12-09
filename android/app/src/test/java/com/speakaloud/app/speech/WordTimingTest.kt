package com.speakaloud.app.speech

import org.junit.Assert.*
import org.junit.Test

class WordTimingTest {
    @Test fun wordRangesPreserveOriginalUtf16OffsetsAndContractions() {
        val text = "😀 We’re well-known: 12.5% café."
        val chunk = SpeechChunk(text, 17)
        val words = WordTiming.words(chunk)
        assertEquals(listOf("we're", "well-known", "12.5", "%", "café"), words.map { it.text })
        assertEquals(listOf("We’re", "well-known", "12.5", "%", "café"),
            words.map { text.substring(it.start - 17, it.end - 17) })
    }

    @Test fun acousticIntervalsMapToSourceAndRejectInvalidResults() {
        val words = WordTiming.words(SpeechChunk("Two words.", 40))
        val valid = listOf(WordTiming.Interval(0.1f, 0.4f), WordTiming.Interval(0.5f, 1f))
        val marks = WordTiming.marks(words, valid, 1f)
        assertEquals(listOf(100L, 500L), marks.map { it.millis })
        assertEquals(listOf(40, 44), marks.map { it.start })
        assertTrue(WordTiming.marks(words, valid.take(1), 1f).isEmpty())
        assertTrue(WordTiming.marks(words, valid.reversed(), 1f).isEmpty())
        assertTrue(WordTiming.marks(words, listOf(WordTiming.Interval(Float.NaN, 0.4f), valid[1]), 1f).isEmpty())
        assertTrue(WordTiming.marks(words, valid, 0.5f).isEmpty())
    }

    @Test fun phonemesConvertStressDiphthongsAndUnknownPronunciations() {
        val phones = WordTiming.phones("ˈtaɪgə".codePoints().toArray(), listOf("aj", "t", "ɡ", "ə"))
        assertEquals(listOf("t", "aj", "ɡ", "ə"), phones)
        assertEquals(listOf("spn"), WordTiming.phones(intArrayOf(32), listOf("t")))
    }
}
