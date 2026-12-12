package com.speakaloud.app

import android.graphics.PointF
import android.graphics.RectF
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.text.PDFTextStripper
import com.tom_roush.pdfbox.text.TextPosition
import com.tom_roush.pdfbox.cos.COSName
import com.tom_roush.pdfbox.cos.COSStream
import com.tom_roush.pdfbox.pdmodel.font.PDFont
import com.tom_roush.pdfbox.pdmodel.font.PDVectorFont
import com.tom_roush.pdfbox.pdmodel.font.PDSimpleFont
import com.tom_roush.pdfbox.pdmodel.font.PDTrueTypeFont
import com.tom_roush.pdfbox.pdmodel.font.PDType0Font
import com.tom_roush.pdfbox.pdmodel.font.PDCIDFontType2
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

    fun paragraphStarts(): List<Int> {
        data class Line(val start: Int, val end: Int, val bounds: RectF)
        var offset = 0
        val lines = text.split('\n').mapNotNull { value ->
            val start = offset
            offset += value.length + 1
            val visible = wordsIn(start, start + value.length).filter { word ->
                text.substring(word.start, word.end).any { it.isLetterOrDigit() } &&
                    englishExcludedRanges.none { word.start in it }
            }
            if (visible.isEmpty()) null else Line(visible.first().start, visible.last().end, RectF().apply {
                visible.forEach { union(it.bounds) }
            })
        }
        if (lines.isEmpty()) return emptyList()
        val steps = lines.zipWithNext().map { (a, b) -> b.bounds.centerY() - a.bounds.centerY() }
            .filter { it > 0 }.sorted()
        val typicalStep = steps.getOrNull((steps.size - 1).coerceAtLeast(0) / 2) ?: Float.MAX_VALUE
        val heights = lines.map { it.bounds.height() }.sorted()
        val height = heights[heights.size / 2]
        val margin = lines.minOf { it.bounds.left }
        return listOf(lines.first().start) + lines.zipWithNext().mapNotNull { (previous, current) ->
            val blankLine = Regex("\\r?\\n\\s*\\r?\\n")
                .containsMatchIn(text.substring(previous.end, current.start))
            val spaced = current.bounds.centerY() - previous.bounds.centerY() > typicalStep * 1.45f
            val indented = current.bounds.left > margin + height * 0.8f &&
                current.bounds.left > previous.bounds.left + height * 0.6f &&
                text.substring(previous.start, previous.end).trimEnd().lastOrNull()?.let { it in ".!?:" } == true
            current.start.takeIf { blankLine || spaced || indented }
        }
    }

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
        val outlines = mutableMapOf<Pair<PDFont, Int>, RectF?>()
        fun positionBounds(position: TextPosition) = bounds(position, crop.width, crop.height, rotation, outlines)
        val fontSamples = mutableMapOf<String, MutableList<String>>()
        val fontRuns = mutableListOf<Pair<IntRange, Map<String, String>>>()
        val checkedFonts = mutableSetOf<String>()
        val arabicFontHints = mutableSetOf<String>()
        data class ReorderedGlyph(val value: String, val font: String, val bounds: RectF)
        data class ReorderedRun(val start: Int, val text: String, val glyphs: List<ReorderedGlyph>)
        val reordered = mutableListOf<ReorderedRun>()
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
                    reordered += ReorderedRun(start, text, positions.mapIndexed { i, position ->
                        ReorderedGlyph(values[i], position.font.name, positionBounds(position))
                    })
                    return
                }
                var offset = start
                positions.forEachIndexed { index, position ->
                    val value = values[index]
                    fontRuns += (offset until offset + value.length) to mapOf(position.font.name to position.unicode)
                    if (value.any { !it.isWhitespace() }) {
                        glyphs += PdfWord(offset, offset + value.length, positionBounds(position))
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
        val arabicFonts = arabicFonts(fontSamples, arabicFontHints)
        val excluded = fontRuns.filter { (_, fonts) -> isArabicRun(fonts, arabicFonts) }.map { it.first }.toMutableList()
        reordered.forEach { run ->
            val safe = run.glyphs.filter { it.font !in arabicFonts }
            val characters = safe.flatMap { glyph -> glyph.value.map { it to glyph.bounds } }
            val mapping = orderedMapping(characters.map { it.first }.joinToString(""), run.text)
            if (run.glyphs.any { it.font in arabicFonts } && mapping != null) {
                val mapped = mapping.map { it.second }.toSet()
                mapping.forEach { (source, target) ->
                    glyphs += PdfWord(run.start + target, run.start + target + 1, characters[source].second)
                }
                val arabicBounds = RectF()
                run.glyphs.filter { it.font in arabicFonts }.forEach { arabicBounds.union(it.bounds) }
                run.text.indices.filter { it !in mapped }.forEach { index ->
                    excluded += run.start + index..run.start + index
                    if (!run.text[index].isWhitespace()) {
                        glyphs += PdfWord(run.start + index, run.start + index + 1, arabicBounds)
                    }
                }
            } else {
                val box = RectF()
                run.glyphs.forEach { box.union(it.bounds) }
                if (!box.isEmpty) glyphs += PdfWord(run.start, run.start + run.text.length, box)
                if (isArabicRun(run.glyphs.groupBy { it.font }.mapValues { (_, items) ->
                    items.joinToString("") { it.value }
                }, arabicFonts)) {
                    excluded += run.start until run.start + run.text.length
                }
            }
        }
        glyphs.sortBy { it.start }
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
        return PdfPageText(text, if (sideways) crop.height else crop.width,
            if (sideways) crop.width else crop.height, words, excluded)
    }

    // RTL normalization reorders the Arabic but leaves the surrounding English in source order.
    private fun orderedMapping(source: String, target: String): List<Pair<Int, Int>>? {
        if (source.length.toLong() * target.length > 1_000_000) return null
        fun matches(a: Char, b: Char) = a == b || (a == '(' && b == ')') || (a == ')' && b == '(')
        val lengths = Array(source.length + 1) { IntArray(target.length + 1) }
        for (i in source.indices.reversed()) for (j in target.indices.reversed()) {
            lengths[i][j] = if (matches(source[i], target[j])) 1 + lengths[i + 1][j + 1]
                else maxOf(lengths[i + 1][j], lengths[i][j + 1])
        }
        val result = mutableListOf<Pair<Int, Int>>()
        var i = 0
        var j = 0
        while (i < source.length && j < target.length) {
            if (matches(source[i], target[j])) { result += i++ to j++ }
            else if (lengths[i + 1][j] > lengths[i][j + 1]) i++ else j++
        }
        val matched = result.map { it.first }.toSet()
        val used = result.map { it.second }.toMutableSet()
        source.indices.filter { it !in matched && !source[it].isWhitespace() && !source[it].isLetterOrDigit() }
            .forEach { index ->
                target.indices.firstOrNull { it !in used && matches(source[index], target[it]) }?.let {
                    result += index to it
                    used += it
                }
            }
        return result.takeIf { source.indices.all { !source[it].isLetterOrDigit() || it in matched } }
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

    private fun bounds(
        position: TextPosition, width: Float, height: Float, rotation: Int,
        outlines: MutableMap<Pair<PDFont, Int>, RectF?>,
    ): RectF {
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
        // TextPosition's estimated height can be shorter than the actual drawn glyph.
        position.characterCodes.forEach { code ->
            val key = position.font to code
            if (key !in outlines) outlines[key] = outlineBounds(position.font, code)
            outlines[key]?.let { ink ->
                listOf(ink.left to ink.top, ink.right to ink.top, ink.right to ink.bottom, ink.left to ink.bottom)
                    .forEach { (x, y) ->
                        val point = matrix.transformPoint(x, y)
                        val displayed = displayPoint(point.x, point.y, width, height, rotation)
                        box.union(displayed.x, displayed.y)
                    }
            }
        }
        box.inset(-0.5f, -0.5f)
        return box
    }

    private fun outlineBounds(font: PDFont, code: Int): RectF? = runCatching {
        val path = when (font) {
            is PDVectorFont -> font.getPath(code)
            is PDSimpleFont -> font.getPath(font.encoding.getName(code))
            else -> return@runCatching null
        }
        val ink = RectF()
        path.computeBounds(ink, true)
        if (ink.isEmpty) return@runCatching null
        val units = when (font) {
            is PDTrueTypeFont -> font.trueTypeFont.unitsPerEm
            is PDType0Font -> (font.descendantFont as? PDCIDFontType2)?.trueTypeFont?.unitsPerEm
            else -> null
        } ?: 1000
        val normalization = 1000f / units.coerceAtLeast(1)
        val points = listOf(ink.left to ink.top, ink.right to ink.top, ink.right to ink.bottom, ink.left to ink.bottom)
            .map { (x, y) -> font.fontMatrix.transformPoint(x * normalization, y * normalization) }
        RectF(points.minOf { it.x }, points.minOf { it.y }, points.maxOf { it.x }, points.maxOf { it.y })
    }.getOrNull()

    internal fun displayPoint(x: Float, y: Float, width: Float, height: Float, rotation: Int): PointF =
        when (rotation) {
            90 -> PointF(y, x)
            180 -> PointF(width - x, y)
            270 -> PointF(height - y, width - x)
            else -> PointF(x, height - y)
        }
}
