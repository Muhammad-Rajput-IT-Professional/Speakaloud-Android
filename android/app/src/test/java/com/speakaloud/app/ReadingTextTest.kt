package com.speakaloud.app

import org.junit.Assert.*
import org.junit.Test

class ReadingTextTest {
    @Test fun chunksKeepSourceOffsetsAndRespectCursor() {
        val text = "First sentence. Second sentence! Third sentence."
        val chunks = ReadingText.chunks(text, text.indexOf("Second"))
        assertEquals(listOf("Second sentence! ", "Third sentence."), chunks.map { text.substring(it.start, it.end) })
    }

    @Test fun oversizedSentencesDoNotDropWordsOrSplitSurrogatePairs() {
        val text = "a".repeat(7) + "\uD83D\uDE00" + "b".repeat(31)
        val chunks = ReadingText.chunks(text, limit = 8)
        assertEquals(text, chunks.joinToString("") { text.substring(it.start, it.end) })
        assertTrue(chunks.all { it.end - it.start <= 8 })
        assertTrue(chunks.none { text[it.end - 1].isHighSurrogate() })
    }

    @Test fun dictionaryMatchesWholeTermsAndKeepsReplacementLiteral() {
        val rules = ReadingText.parseDictionary("AMA = Azure Monitor Agent\ncost = \$5\nC++ = C plus plus")
        assertEquals("Azure Monitor Agent drama \$5 C plus plus", ReadingText.applyDictionary("ama drama cost C++", rules))
    }

    @Test(expected = IllegalArgumentException::class)
    fun malformedRuleDoesNotSilentlyEraseText() {
        ReadingText.parseDictionary("missing separator")
    }

    @Test fun emptyInputHasNoChunks() {
        assertTrue(ReadingText.chunks(" \n ").isEmpty())
    }

    @Test fun notesParagraphsStartAtNonblankLinesNotAtEverySentence() {
        val text = "First sentence. Still here.\n\n Second paragraph.\nThird paragraph."
        assertEquals(listOf(0, text.indexOf("Second"), text.indexOf("Third")), ReadingText.paragraphStarts(text))
    }

    @Test fun sentenceSkipDoesNotStopAtAnArtificialSynthesisChunkBoundary() {
        val text = "Long " + "sentence ".repeat(260) + "ends.\n Next sentence."
        assertTrue(ReadingText.chunks(text, locale = java.util.Locale.US).size > 2)
        assertEquals(text.indexOf("Next"), ReadingText.nextSentenceStart(text, 0, java.util.Locale.US))
        assertNull(ReadingText.nextSentenceStart(text, text.indexOf("Next"), java.util.Locale.US))
    }

    @Test fun previousSentenceSkipsTheCurrentSentenceAndPreservesRealBoundaries() {
        val text = "  First sentence. Second " + "word ".repeat(400) + "ends.\n\n Third sentence."
        val second = text.indexOf("Second")
        val third = text.indexOf("Third")
        assertNull(ReadingText.previousSentenceStart(text, 2, java.util.Locale.US))
        assertNull(ReadingText.previousSentenceStart(text, 8, java.util.Locale.US))
        assertEquals(2, ReadingText.previousSentenceStart(text, second, java.util.Locale.US))
        assertEquals(2, ReadingText.previousSentenceStart(text, second + 500, java.util.Locale.US))
        assertEquals(second, ReadingText.previousSentenceStart(text, third, java.util.Locale.US))
        assertEquals(second, ReadingText.previousSentenceStart(text, third + 8, java.util.Locale.US))
        assertNull(ReadingText.previousSentenceStart("", 0, java.util.Locale.US))
    }

    @Test fun continuousQueueKeepsParagraphsAndOriginalSentenceIndicesAfterCursorAndDeletedRules() {
        val text = "Before cursor. Remove.\n\nRead this paragraph. Next sentence!"
        val chunks = ReadingText.chunks(text, locale = java.util.Locale.ENGLISH)
        val queue = ReadingText.queue(chunks, 1, { text.substring(it.start, it.end) }) {
            if (it.trim() == "Remove.") "" else ReadingText.applyDictionary(it, emptyList())
        }
        assertEquals("Read this paragraph. Next sentence!", queue.text)
        assertEquals(listOf(2, 3), queue.passages.map { it.sourceIndex })
        assertEquals(2, queue.passageAt(0)?.sourceIndex)
        assertEquals(3, queue.passageAt(queue.text.indexOf("Next"))?.sourceIndex)
        assertNull(queue.passageAt(queue.text.length))
        assertNull(queue.passageAt(-1))
    }

    @Test fun pronunciationChangeInOnePassageDoesNotBreakLaterWordMappingOrSkip() {
        val text = "AMA works.  Read\nthis next."
        val chunks = ReadingText.chunks(text, locale = java.util.Locale.ENGLISH)
        val queue = ReadingText.queue(chunks, 0, { text.substring(it.start, it.end) }) {
            ReadingText.applyDictionary(it, listOf("AMA" to "Azure Monitor Agent"))
        }
        assertEquals("Azure Monitor Agent works. Read this next.", queue.text)
        val start = queue.text.indexOf("this")
        val passage = queue.passageAt(start)!!
        assertEquals(1, passage.sourceIndex)
        val range = ReadingText.sourceRange(passage.source, passage.spoken,
            start - passage.start, start - passage.start + 4)!!
        assertEquals(text.indexOf("this"), chunks[passage.sourceIndex].start + range.first)
        val skipped = ReadingText.queue(chunks, passage.sourceIndex, { text.substring(it.start, it.end) }) {
            ReadingText.applyDictionary(it, emptyList())
        }
        assertEquals("Read this next.", skipped.text)
    }
}
