package com.speakaloud.app

import android.graphics.PointF
import android.graphics.RectF
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.text.PDFTextStripper
import com.tom_roush.pdfbox.text.TextPosition
import com.tom_roush.pdfbox.cos.COSName
import com.tom_roush.pdfbox.cos.COSStream
import com.tom_roush.pdfbox.pdmodel.font.PDFont
import com.tom_roush.fontbox.cmap.CMapParser
import java.io.StringWriter
import java.text.Normalizer
import kotlin.math.hypot

data class PdfWord(val start: Int, val end: Int, val bounds: RectF)

data class PdfPageText(
    val text: String,
    val width: Float,
    val height: Float,
    val words: List<PdfWord>,
    val englishExcludedRanges: List<IntRange> = emptyList(),
) {
    fun wordAt(x: Float, y: Float, tolerance: Float = 0f): PdfWord? {
        words.filter { it.bounds.contains(x, y) }.minByOrNull { it.bounds.width() * it.bounds.height() }?.let { return it }
        return words.map { word ->
            val r = word.bounds
            word to hypot(maxOf(r.left - x, 0f, x - r.right), maxOf(r.top - y, 0f, y - r.bottom))
        }.filter { it.second <= tolerance }.minByOrNull { it.second }?.first
    }

    fun wordsIn(start: Int, end: Int) = words.filter { it.start < end && it.end > start }

    companion object {
        val EMPTY = PdfPageText("", 1f, 1f, emptyList())
    }
}

object PositionedPdfText {
    fun extract(document: PDDocument, index: Int): PdfPageText {
        val page = document.getPage(index)
        val crop = page.cropBox
        val rotation = ((page.rotation % 360) + 360) % 360
        val sideways = rotation == 90 || rotation == 270
        val output = StringWriter()
        val glyphs = mutableListOf<PdfWord>()
        val fontSamples = mutableMapOf<String, MutableList<String>>()
        val fontRuns = mutableListOf<Pair<IntRange, Map<String, String>>>()
        val checkedFonts = mutableSetOf<String>()
        val arabicFontHints = mutableSetOf<String>()
        val stripper = object : PDFTextStripper() {
            override fun writeString(text: String, positions: MutableList<TextPosition>) {
                val start = output.buffer.length
                output.write(text)
                // Dropping legacy Arabic whitespace glyphs can join garbage into apparent Latin words.
                val byFont = positions.groupBy { it.font.name }
                byFont.forEach { (font, items) ->
                    fontSamples.getOrPut(font) { mutableListOf() } += items.joinToString("") { it.unicode }
                    if (checkedFonts.add(font) && hasArabicMapping(items.first().font)) arabicFontHints += font
                }
                val values = positions.map { Normalizer.normalize(it.unicode, Normalizer.Form.NFKC) }
                if (values.joinToString("") != text) {
                    fontRuns += (start until start + text.length) to byFont.mapValues { (_, items) ->
                        items.joinToString("") { it.unicode }
                    }
                    // PDFBox may reorder RTL text or normalize ligatures. Preserve its logical word and its full geometry.
                    val box = RectF()
                    positions.forEach { box.union(bounds(it, crop.width, crop.height, rotation)) }
                    if (!box.isEmpty) glyphs += PdfWord(start, start + text.length, box)
                    return
                }
                var offset = start
                positions.forEachIndexed { index, position ->
                    val value = values[index]
                    fontRuns += (offset until offset + value.length) to mapOf(position.font.name to position.unicode)
                    if (value.any { !it.isWhitespace() }) {
                        glyphs += PdfWord(offset, offset + value.length, bounds(position, crop.width, crop.height, rotation))
                    }
                    offset += value.length
                }
            }
        }.apply {
            startPage = index + 1
            endPage = index + 1
            sortByPosition = true
        }
        stripper.writeText(document, output)
        val text = output.toString()
        var glyphIndex = 0
        val words = Regex("\\S+").findAll(text).mapNotNull { match ->
            val start = match.range.first
            val end = match.range.last + 1
            while (glyphIndex < glyphs.size && glyphs[glyphIndex].end <= start) glyphIndex++
            val box = RectF()
            var i = glyphIndex
            while (i < glyphs.size && glyphs[i].start < end) {
                box.union(glyphs[i].bounds)
                i++
            }
            if (box.isEmpty) null else PdfWord(start, end, box)
        }.toList()
        val arabicFonts = arabicFonts(fontSamples, arabicFontHints)
        val excluded = fontRuns.filter { (_, fonts) -> isArabicRun(fonts, arabicFonts) }.map { it.first }
        return PdfPageText(text, if (sideways) crop.height else crop.width,
            if (sideways) crop.width else crop.height, words, excluded)
    }

    internal fun arabicFonts(samples: Map<String, List<String>>, hints: Set<String> = emptySet()): Set<String> =
        samples.filter { (font, words) ->
            val characters = words.joinToString("").codePoints().toArray()
            val broken = characters.count {
                Character.getType(it) == Character.CONTROL.toInt() && it != 9 && it != 10 && it != 13
            }
            val latin = characters.count { Character.isLetter(it) &&
                Character.UnicodeScript.of(it) == Character.UnicodeScript.LATIN }
            // Broken legacy encodings can accidentally spell Latin pairs among mostly control glyphs.
            val corrupted = broken >= 3 && broken > latin
            (font in hints || words.any { word -> word.codePoints().anyMatch(PdfSpeechText::isArabic) }) &&
                (corrupted || words.none { word -> Regex("\\p{IsLatin}{2,}").containsMatchIn(word) })
        }.keys

    internal fun isArabicRun(fonts: Map<String, String>, arabicFonts: Set<String>): Boolean =
        fonts.keys.any { it in arabicFonts } &&
            fonts.none { (font, text) -> font !in arabicFonts && text.codePoints().anyMatch(Character::isLetterOrDigit) }

    private fun hasArabicMapping(font: PDFont): Boolean {
        val dictionary = font.cosObject
        val first = dictionary.getInt(COSName.FIRST_CHAR, -1)
        val last = dictionary.getInt(COSName.LAST_CHAR, -1)
        if (first < 0 || last !in first..255) return false
        val stream = dictionary.getDictionaryObject(COSName.TO_UNICODE) as? COSStream ?: return false
        val cmap = runCatching { stream.createInputStream().use { CMapParser().parse(it) } }.getOrNull() ?: return false
        var arabic = 0
        var latin = 0
        for (code in first..last) {
            cmap.toUnicode(code)?.codePoints()?.forEach { cp ->
                if (PdfSpeechText.isArabic(cp)) arabic++
                else if (Character.isLetter(cp) && Character.UnicodeScript.of(cp) == Character.UnicodeScript.LATIN) latin++
            }
        }
        return arabic >= 2 && arabic > latin * 2
    }

    private fun bounds(position: TextPosition, width: Float, height: Float, rotation: Int): RectF {
        val matrix = position.textMatrix
        val length = hypot(matrix.scaleX, matrix.shearY).coerceAtLeast(0.001f)
        val ux = matrix.scaleX / length
        val uy = matrix.shearY / length
        val advance = position.widthDirAdj.coerceAtLeast(0.5f)
        val ascent = position.heightDir.coerceAtLeast(1f) * 1.3f
        val descent = ascent * 0.22f
        val box = RectF()
        val points = listOf(0f to -descent, advance to -descent, advance to ascent, 0f to ascent).map { (u, v) ->
            displayPoint(matrix.translateX + ux * u - uy * v, matrix.translateY + uy * u + ux * v,
                width, height, rotation)
        }
        box.set(points.minOf { it.x }, points.minOf { it.y }, points.maxOf { it.x }, points.maxOf { it.y })
        return box
    }

    internal fun displayPoint(x: Float, y: Float, width: Float, height: Float, rotation: Int): PointF =
        when (rotation) {
            90 -> PointF(y, x)
            180 -> PointF(width - x, y)
            270 -> PointF(height - y, width - x)
            else -> PointF(x, height - y)
        }
}
