package com.speakaloud.app.speech

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SpeechProtocolTest {
    @Test fun edgeReadsSentencesAndParagraphsTogetherInsteadOfRequestingEveryFullStop() {
        val text = "First sentence ends here. The next sentence follows.\n\n" +
            "This is another paragraph. It should not need another request."
        assertEquals(listOf(SpeechChunk(text, 0)), SpeechText.chunksForEngine(text, "edge"))
    }

    @Test fun longEdgePassagesPreferSentenceBoundariesAndKeepAbsoluteOffsets() {
        val first = "A flowing sentence contains many readable words ".repeat(25).trim() + ". "
        val text = first + "The following paragraph also contains readable words ".repeat(45).trim() + "."
        val chunks = SpeechText.chunksForEngine(text, "edge")
        assertEquals(first, chunks.first().text)
        assertTrue(chunks.all { it.text.length <= 1800 })
        assertEquals(text, chunks.joinToString("") { it.text })
        chunks.forEach { assertEquals(text.substring(it.start, it.end), it.text) }
    }

    @Test fun providersWithoutWordMarksKeepSentenceLevelProgressWhileBuffering() {
        val text = "First sentence ends here. The next sentence follows. Third sentence."
        listOf("android:com.google.android.tts").forEach { engine ->
            val chunks = SpeechText.chunksForEngine(text, engine)
            assertEquals(3, chunks.size)
            assertEquals(text, chunks.joinToString("") { it.text })
        }

    }

    @Test fun localWordTimingsAllowCombiningSentencesWithoutLosingOffsets() {
        val text = "First sentence ends here. The next sentence follows. Third sentence."
        listOf("piper", "kokoro").forEach { engine ->
            assertEquals(listOf(SpeechChunk(text, 0)), SpeechText.chunksForEngine(text, engine))
            val long = text.repeat(12)
            val chunks = SpeechText.chunksForEngine(long, engine)
            assertTrue(chunks.first().text.length <= 96)
            assertTrue(chunks.all { it.text.length <= 320 })
            assertEquals(long, chunks.joinToString("") { it.text })
            chunks.forEach { assertEquals(long.substring(it.start, it.end), it.text) }
        }
    }

    @Test fun cloudAndAndroidKeepLongSentencesInOneRequestWithoutIncreasingLocalInferenceLimits() {
        val text = "This is a continuous passage without a printed line interruption ".repeat(9).trim() + "."
        listOf("edge", "android:com.google.android.tts").forEach { engine ->
            assertEquals(listOf(SpeechChunk(text, 0)), SpeechText.chunksForEngine(text, engine))
        }
        listOf("piper", "kokoro").forEach { engine ->
            val chunks = SpeechText.chunksForEngine(text, engine)
            assertTrue(chunks.size > 1)
            assertTrue(chunks.all { it.text.length <= 320 })
            assertEquals(text, chunks.joinToString("") { it.text })
        }
    }

    @Test fun currentEdgeV2TokenMatchesIndependentUpstreamVectors() {
        assertEquals(
            "2CD23A2CA0B2595A-F3C846C370E05F9CC83ACC5F995C5F5D87A4D0F14CE8936A0F902E64099E38A2",
            EdgeToken.generate(1_700_000_000),
        )
        assertEquals(
            "A23889F723481AEF-0B7DB8B2305F63CA6E2141B4266292A2051B857E7AA292C057E7A642FBAAC82A",
            EdgeToken.generate(1_796_778_000),
        )
        assertEquals(
            "52BC7A17B50DFEC9-28C4394775C8751CD2F6859C030C06DB1489ACAB3B3A7651831FC26895177ED6",
            EdgeToken.generate(0),
        )
    }

    @Test fun tokenUsesFiveMinuteWindowsWithoutLegacyHashFallback() {
        val first = EdgeToken.generate(1_700_000_100)
        assertEquals(first, EdgeToken.generate(1_700_000_399))
        assertNotEquals(first, EdgeToken.generate(1_700_000_400))
    }

    @Test fun chunkRangesReferToOriginalTextIncludingWhitespaceAndNonBmpCharacters() {
        val text = "  First 👋 sentence.\n\nSecond & third sentence! " + "最後の文 ".repeat(120)
        val chunks = SpeechText.chunks(text, 24)
        assertTrue(chunks.size > 2)
        chunks.forEach {
            assertEquals(text.substring(it.start, it.end), it.text)
            assertFalse(Character.isLowSurrogate(it.text.first()))
            assertFalse(Character.isHighSurrogate(it.text.last()))
            assertTrue(it.text.length <= 24)
        }
        assertEquals(text, chunks.joinToString("") { it.text })
        chunks.zipWithNext().forEach { (a, b) -> assertEquals(a.end, b.start) }
    }

    @Test fun longUnbrokenUnicodeTextAlwaysAdvancesWithoutSplittingSurrogatePairs() {
        val text = "😀".repeat(1000)
        val chunks = SpeechText.chunks(text, 3)
        assertEquals(text, chunks.joinToString("") { it.text })
        assertEquals(1000, chunks.size)
        assertTrue(chunks.all { it.text.length == 2 })
    }

    @Test fun blankChunksAreNotSynthesizedButLaterOffsetsStayAbsolute() {
        val text = " ".repeat(660) + "Read this."
        val chunks = SpeechText.chunks(text)
        assertEquals(1, chunks.size)
        assertEquals("Read this.", chunks.single().text.trim())
        val chunk = chunks.single()
        assertEquals(text.substring(chunk.start, chunk.end), chunk.text)
        assertEquals(text.length, chunk.end)
    }

    @Test fun ssmlEscapesMarkupAndReplacesOnlyXmlIncompatibleCodepoints() {
        assertEquals(
            "&lt;tag a=&quot;b&quot;&gt;&amp;&apos;😀 \n\t",
            SpeechText.xml("<tag a=\"b\">&'😀\u0000\n\t"),
        )
        val chunks = SpeechText.chunks("&<'\"😀".repeat(400))
        assertTrue(chunks.all { SpeechText.xml(it.text).toByteArray(Charsets.UTF_8).size < 4096 })
    }
}
