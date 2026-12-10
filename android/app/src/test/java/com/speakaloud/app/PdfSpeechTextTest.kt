package com.speakaloud.app

import org.junit.Assert.*
import org.junit.Test
import java.util.Locale

class PdfSpeechTextTest {
    private fun page(text: String, excluded: List<IntRange> = emptyList()) =
        PdfPageText(text, 600f, 800f, emptyList(), excluded)

    @Test fun printedLineBreaksReflowBeforeSentenceSegmentation() {
        val source = List(8) { "the same sentence continues across another printed line" }.joinToString("\r\n") + "."
        val prepared = PdfSpeechText.prepare(page(source), "en-US")
        val chunks = prepared.chunks(locale = Locale.US)
        assertTrue(prepared.text.length > 320)
        assertEquals(1, chunks.size)
        assertFalse(prepared.text.contains('\n'))
        assertEquals(source.replace("\r\n", " "), prepared.withinSource(chunks[0].start, chunks[0].end).text)
    }

    @Test fun englishSkipsArabicAndFoldsAccentsWithoutRemovingTransliteratedNames() {
        val source = "Al-Hasan \u0627\u0644\u0639\u0631\u0628\u064a\u0629 and caf\u00e9 remain."
        val prepared = PdfSpeechText.prepare(page(source), "en-GB")
        assertEquals("Al-Hasan and cafe remain.", prepared.text)
        val start = prepared.text.indexOf("remain")
        val range = prepared.sourceRanges(start, start + 6).single()
        assertEquals("remain", source.substring(range.first, range.last + 1))
        val arabic = source.indexOf('\u0627')
        assertTrue(prepared.sourceRanges().none { arabic in it })
    }

    @Test fun damagedArabicFontRunsCannotLeakAsciiGlyphsOrArtificialSentenceBreaks() {
        val source = "English continues\r\nC1E ?\u0007$\r\ninside the same sentence."
        val damaged = source.indexOf("C1E") until source.indexOf("\r\ninside")
        val prepared = PdfSpeechText.prepare(page(source, listOf(damaged)), "en_US")
        assertEquals("English continues inside the same sentence.", prepared.text)
        assertEquals(1, prepared.chunks(locale = Locale.US).size)
        assertTrue(prepared.sourceRanges().none { damaged.first in it })
    }

    @Test fun englishFoldsPrecomposedAndCombiningDiacriticsAndKeepsOriginalWordRanges() {
        val source = "\uD83D\uDE00 Mu\u1E25ammad and Muh\u0323ammad: \u1E24a\u1E0Drat \u1E63\u0101\u1E25ib."
        val prepared = PdfSpeechText.prepare(page(source), "en-US")
        assertEquals("\uD83D\uDE00 Muhammad and Muhammad: Hadrat sahib.", prepared.text)
        var from = 0
        listOf("Mu\u1E25ammad", "Muh\u0323ammad").forEach { original ->
            val spoken = prepared.text.indexOf("Muhammad", from)
            val range = prepared.sourceRanges(spoken, spoken + 8).single()
            assertEquals(original, source.substring(range.first, range.last + 1))
            from = spoken + 8
        }
        val dot = source.indexOf('\u0323')
        val h = prepared.text.indexOf("Muhammad", prepared.text.indexOf("Muhammad") + 1) + 2
        assertEquals((dot - 1)..dot, prepared.sourceRanges(h, h + 1).single())
    }

    @Test fun englishFoldsLigaturesAndStrokedLatinButPreservesPunctuationAndOtherLanguages() {
        val source = "caf\u00E9, \uFB01ne \u0141\u00F3d\u017A, \u00C6sir, \u00DF, \u0127. Don't pay 12.5%!"
        val prepared = PdfSpeechText.prepare(page(source), "en-GB")
        assertEquals("cafe, fine Lodz, AEsir, ss, h. Don't pay 12.5%!", prepared.text)
        val ligature = prepared.text.indexOf("fine")
        val range = prepared.sourceRanges(ligature, ligature + 2).single()
        assertEquals("\uFB01", source.substring(range.first, range.last + 1))
        listOf("fr-FR", "ar-SA", null).forEach {
            assertEquals(source, PdfSpeechText.prepare(page(source), it).text)
        }
    }

    @Test fun arabicAndUnknownVoicesKeepArabicText() {
        val source = "English \u0639\u0631\u0628\u064a"
        val p = page(source, listOf(8 until source.length))
        listOf("ar-SA", null).forEach { language ->
            assertEquals(source, PdfSpeechText.prepare(p, language).text)
        }
    }

    @Test fun cursorInSkippedArabicStartsAtNextEnglishWordAndPreservesOffsets() {
        val source = "First. \u0639\u0631\u0628\u064a Next English sentence."
        val prepared = PdfSpeechText.prepare(page(source), "en-AU")
        val chunks = prepared.chunks(source.indexOf('\u0639'), Locale.US)
        assertEquals(source.indexOf("Next"), chunks.first().start)
        val spoken = prepared.withinSource(chunks.first().start, chunks.first().end)
        assertEquals("Next English sentence.", spoken.text)
        val range = spoken.sourceRanges(5, 12).single()
        assertEquals("English", source.substring(range.first, range.last + 1))
        assertTrue(prepared.chunks(source.length).isEmpty())
    }

    @Test fun wrappedHyphenatedNamesAndSurrogateOffsetsStayIntact() {
        val source = "Al-\r\nHasan uses soft\u00adware and well-\nknown names \uD83D\uDE00."
        val prepared = PdfSpeechText.prepare(page(source), "en-US")
        assertEquals("Al-Hasan uses software and well-known names \uD83D\uDE00.", prepared.text)
        val emoji = prepared.text.indexOf("\uD83D\uDE00")
        val range = prepared.sourceRanges(emoji, emoji + 2).single()
        assertEquals("\uD83D\uDE00", source.substring(range.first, range.last + 1))
    }

    @Test fun fontDetectionKeepsLatinTextInSharedUnicodeFonts() {
        val samples = mapOf(
            "legacy-arabic" to listOf("\u0627\u0644\u0639\u0631\u0628\u064a\u0629", "C\u0661E", "?\u0007"),
            "english" to listOf("Al-Hasan", "English"),
            "shared" to listOf("\u0639\u0631\u0628\u064a", "English"),
        )
        assertEquals(setOf("legacy-arabic"), PositionedPdfText.arabicFonts(samples))
        assertEquals(setOf("markers"), PositionedPdfText.arabicFonts(
            mapOf("markers" to listOf("<7", "-", "?"), "shared" to listOf("English")), setOf("markers", "shared")))
        assertTrue(PositionedPdfText.isArabicRun(mapOf("legacy" to "<7", "latin" to "-"), setOf("legacy")))
        assertFalse(PositionedPdfText.isArabicRun(mapOf("legacy" to "<7", "latin" to "By"), setOf("legacy")))
    }

    @Test fun corruptedArabicEncodingCanContainAccidentalLatinPairsWithoutHidingRealEnglishFonts() {
        val controls = "\u0004\u0004\u0015\u0018\u0004"
        val samples = mapOf(
            "legacy" to listOf(controls, "AB", "#"),
            "shared" to listOf("\u0627\u0628", "We go by bus.", controls),
            "unknown" to listOf(controls, "AB"),
        )
        assertEquals(setOf("legacy"), PositionedPdfText.arabicFonts(samples, setOf("legacy", "shared")))
    }
}
