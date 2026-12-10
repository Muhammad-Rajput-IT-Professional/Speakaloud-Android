package com.speakaloud.app

import android.content.Context
import android.graphics.Bitmap
import android.graphics.RectF
import android.view.MotionEvent
import android.view.InputDevice
import androidx.test.core.app.ApplicationProvider
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.PDPageContentStream
import com.tom_roush.pdfbox.pdmodel.common.PDRectangle
import com.tom_roush.pdfbox.pdmodel.font.PDType1Font
import com.tom_roush.pdfbox.cos.COSDictionary
import com.tom_roush.pdfbox.cos.COSName
import com.tom_roush.pdfbox.text.PDFTextStripper
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class PdfInteractionTest {
    @Test fun inlineLegacyArabicSymbolsAreSkippedWithoutRemovingEnglishHashes() {
        PDFBoxResourceLoader.init(ApplicationProvider.getApplicationContext())
        PDDocument().use { document ->
            val page = PDPage()
            document.addPage(page)
            val cmap = document.document.createCOSStream().apply {
                createOutputStream().use {
                    it.write(("""
                        /CIDInit /ProcSet findresource begin
                        12 dict begin begincmap
                        /CIDSystemInfo << /Registry (Adobe) /Ordering (UCS) /Supplement 0 >> def
                        /CMapName /InlineArabic def /CMapType 2 def
                        1 begincodespacerange <00> <ff> endcodespacerange
                        2 beginbfchar <01> <0627> <02> <0628> endbfchar
                        endcmap CMapName currentdict /CMap defineresource pop end end
                    """).trimIndent().toByteArray(Charsets.US_ASCII))
                }
            }
            val legacy = PDType1Font(COSDictionary(PDType1Font.HELVETICA.cosObject).apply {
                setName(COSName.BASE_FONT, "InlineArabic")
                setInt(COSName.FIRST_CHAR, 1)
                setInt(COSName.LAST_CHAR, 154)
                setItem(COSName.TO_UNICODE, cmap)
            })
            PDPageContentStream(document, page).use { stream ->
                stream.beginText()
                stream.setFont(PDType1Font.HELVETICA, 18f)
                stream.newLineAtOffset(60f, 700f)
                stream.showText("English")
                stream.setFont(legacy, 18f)
                stream.showText("#")
                stream.setFont(PDType1Font.HELVETICA, 18f)
                stream.showText(". Keep C#, #12 and #topic.")
                stream.endText()
            }
            val extracted = PositionedPdfText.extract(document, 0)
            val prepared = PdfSpeechText.prepare(extracted, "en-US")
            assertEquals("English . Keep C#, #12 and #topic.", prepared.text)
            assertEquals(3, prepared.text.count { it == '#' })
            val original = extracted.text.indexOf('#')
            assertTrue(extracted.englishExcludedRanges.any { original in it })
            assertTrue(prepared.sourceRanges().none { original in it })
            val englishHash = prepared.text.indexOf("C#")
            val range = prepared.sourceRanges(englishHash, englishHash + 2).single()
            assertEquals("C#", extracted.text.substring(range.first, range.last + 1))
            assertEquals(extracted.text.trim(), PdfSpeechText.prepare(extracted, "ar-SA").text)
        }
    }

    @Test fun legacyArabicWhitespaceGlyphsCannotJoinIntoFakeLatinWords() {
        PDFBoxResourceLoader.init(ApplicationProvider.getApplicationContext())
        PDDocument().use { document ->
            val page = PDPage()
            document.addPage(page)
            val cmap = document.document.createCOSStream().apply {
                createOutputStream().use {
                    it.write(("""
                        /CIDInit /ProcSet findresource begin
                        12 dict begin begincmap
                        /CIDSystemInfo << /Registry (Adobe) /Ordering (UCS) /Supplement 0 >> def
                        /CMapName /LegacyArabic def /CMapType 2 def
                        1 begincodespacerange <00> <ff> endcodespacerange
                        3 beginbfchar <01> <0627> <02> <0628> <03> <062A> endbfchar
                        endcmap CMapName currentdict /CMap defineresource pop end end
                    """).trimIndent().toByteArray(Charsets.US_ASCII))
                }
            }
            val dictionary = COSDictionary(PDType1Font.HELVETICA.cosObject).apply {
                setName(COSName.BASE_FONT, "LegacyArabic")
                setInt(COSName.FIRST_CHAR, 1)
                setInt(COSName.LAST_CHAR, 154)
                setItem(COSName.TO_UNICODE, cmap)
            }
            val legacy = PDType1Font(dictionary)
            PDPageContentStream(document, page).use { stream ->
                stream.beginText()
                stream.setFont(PDType1Font.HELVETICA, 18f)
                stream.newLineAtOffset(60f, 700f)
                stream.showText("English F2, 5% + tax remain.")
                stream.newLineAtOffset(0f, -30f)
                val name = page.resources.add(legacy).name
                @Suppress("DEPRECATION")
                stream.appendRawCommands("/$name 18 Tf <0175095002252b03> Tj\n")
                stream.newLineAtOffset(0f, -30f)
                stream.setFont(PDType1Font.HELVETICA, 18f)
                stream.showText("The next English paragraph remains.")
                stream.endText()
            }
            val extracted = PositionedPdfText.extract(document, 0)
            val prepared = PdfSpeechText.prepare(extracted, "en-US")
            assertEquals("English F2, 5% + tax remain. The next English paragraph remains.", prepared.text)
            assertTrue(extracted.englishExcludedRanges.isNotEmpty())
            val next = prepared.text.indexOf("next")
            val range = prepared.sourceRanges(next, next + 4).single()
            assertEquals("next", extracted.text.substring(range.first, range.last + 1))
            assertTrue(PdfSpeechText.prepare(extracted, "ar-SA").text.contains('u'))
        }
    }

    @Test fun wordsRetainExactOffsetsAndCropAndRotationCoordinates() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        PDFBoxResourceLoader.init(context)
        listOf(0, 90, 180, 270).forEach { rotation ->
            PDDocument().use { document ->
                val page = PDPage(PDRectangle(600f, 800f)).apply {
                    cropBox = PDRectangle(50f, 100f, 400f, 600f)
                    this.rotation = rotation
                }

                document.addPage(page)
                PDPageContentStream(document, page).use { stream ->
                    stream.beginText()
                    stream.setFont(PDType1Font.HELVETICA, 18f)
                    stream.newLineAtOffset(100f, 650f)
                    stream.showText("Hello tablet reader.")
                    stream.newLineAtOffset(0f, -30f)
                    stream.showText("Second line stays on the PDF.")
                    stream.endText()
                }
                val text = PositionedPdfText.extract(document, 0)
                assertEquals(if (rotation % 180 == 0) 400f else 600f, text.width, 0.01f)
                assertEquals(if (rotation % 180 == 0) 600f else 400f, text.height, 0.01f)
                assertEquals(listOf("Hello", "tablet", "reader.", "Second", "line", "stays", "on", "the", "PDF."),
                    text.words.map { text.text.substring(it.start, it.end) })
                val point = PositionedPdfText.displayPoint(65f, 555f, 400f, 600f, rotation)
                val first = text.wordAt(point.x, point.y)
                assertNotNull("Glyph hit testing failed at rotation $rotation", first)
                assertEquals("Hello", text.text.substring(first!!.start, first.end))
                val tablet = text.words[1]
                val chunks = ReadingText.chunks(text.text, tablet.start)
                assertTrue(text.text.substring(chunks.first().start, chunks.first().end).startsWith("tablet reader."))
                assertNull(text.wordAt(0f, 0f, 2f))
            }
        }
    }

    @Test fun positionedExtractionPreservesPdfboxUnicodeInsteadOfChangingSymbols() {
        PDFBoxResourceLoader.init(ApplicationProvider.getApplicationContext())
        PDDocument().use { document ->
            val page = PDPage()
            document.addPage(page)
            PDPageContentStream(document, page).use { stream ->
                stream.beginText()
                stream.setFont(PDType1Font.HELVETICA, 18f)
                stream.newLineAtOffset(60f, 600f)
                stream.showText("The value is 5 \u00b5m.")
                stream.endText()
            }
            val expected = PDFTextStripper().apply { sortByPosition = true }.getText(document)
            val actual = PositionedPdfText.extract(document, 0)
            assertEquals(expected, actual.text)
            assertTrue(actual.words.any { actual.text.substring(it.start, it.end) == "\u00b5m." })
        }
    }

    @Test fun doubleTapOnPannedPdfStartsAtWordWithoutMovingViewport() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val view = PdfPageView(context)
        view.layout(0, 0, 1000, 800)
        val word = PdfWord(7, 13, RectF(100f, 450f, 160f, 470f))
        view.setPage(PdfPageText("Before tablet after", 500f, 1000f, listOf(word)),
            Bitmap.createBitmap(500, 1000, Bitmap.Config.ARGB_8888))
        var offset: Int? = null
        view.onWordDoubleTap = { offset = it; view.highlight(it, it + 6) }
        fun event(action: Int, time: Long, down: Long, x: Float, y: Float) {
            val event = MotionEvent.obtain(down, time, action, x, y, 0)
            view.onTouchEvent(event)
            event.recycle()
        }
        event(MotionEvent.ACTION_DOWN, 1000, 1000, 500f, 700f)
        event(MotionEvent.ACTION_MOVE, 1050, 1000, 500f, 200f)
        event(MotionEvent.ACTION_UP, 1080, 1000, 500f, 200f)
        val before = view.screenBounds(word.bounds)
        assertTrue(before.top >= 0 && before.bottom <= view.height)
        val x = before.centerX()
        val y = before.centerY()
        event(MotionEvent.ACTION_DOWN, 1500, 1500, x, y)
        event(MotionEvent.ACTION_UP, 1540, 1500, x, y)
        event(MotionEvent.ACTION_DOWN, 1630, 1630, x, y)
        event(MotionEvent.ACTION_UP, 1670, 1630, x, y)
        assertEquals(7, offset)
        assertEquals(before, view.screenBounds(word.bounds))
        assertEquals("tablet", view.pageText.text.substring(offset!!, offset!! + 6))
        view.clear()
    }

    @Test fun speechWhitespaceNormalizationMapsBackToPdfLineBreaks() {
        val source = "  Hello\n  tablet,\nreader.  "
        val spoken = "Hello tablet, reader."
        val range = ReadingText.sourceRange(source, spoken, 6, 12)!!
        assertEquals("tablet", source.substring(range.first, range.last + 1))
        assertNull(ReadingText.sourceRange(source, "Hello different words", 6, 12))
        assertNull(ReadingText.sourceRange(source, spoken, 0, 100))
    }

    @Test fun pinchingKeepsWordHitTestingAlignedAndRequestsSharperRendering() {
        val view = PdfPageView(ApplicationProvider.getApplicationContext())
        view.layout(0, 0, 1000, 800)
        val word = PdfWord(0, 6, RectF(200f, 150f, 230f, 170f))
        view.setPage(PdfPageText("tablet", 500f, 1000f, listOf(word)),
            Bitmap.createBitmap(500, 1000, Bitmap.Config.ARGB_8888))
        val originalWidth = view.screenBounds(word.bounds).width()
        var resolution = 0
        var selected: Int? = null
        view.onResolutionChanged = { resolution = it }
        view.onWordDoubleTap = { selected = it }
        fun event(time: Long, down: Long, action: Int, vararg points: Pair<Float, Float>) {
            val properties = Array(points.size) { i -> MotionEvent.PointerProperties().apply {
                id = i; toolType = MotionEvent.TOOL_TYPE_FINGER
            } }
            val coordinates = Array(points.size) { i -> MotionEvent.PointerCoords().apply {
                x = points[i].first; y = points[i].second; pressure = 1f; size = 1f
            } }
            val event = MotionEvent.obtain(down, time, action, points.size, properties, coordinates,
                0, 0, 1f, 1f, 0, 0, InputDevice.SOURCE_TOUCHSCREEN, 0)
            view.onTouchEvent(event)
            event.recycle()
        }
        event(1000, 1000, MotionEvent.ACTION_DOWN, 400f to 400f)
        event(1020, 1000, MotionEvent.ACTION_POINTER_DOWN or (1 shl MotionEvent.ACTION_POINTER_INDEX_SHIFT),
            400f to 400f, 600f to 400f)
        event(1070, 1000, MotionEvent.ACTION_MOVE, 300f to 400f, 700f to 400f)
        event(1120, 1000, MotionEvent.ACTION_MOVE, 250f to 400f, 750f to 400f)
        event(1170, 1000, MotionEvent.ACTION_POINTER_UP or (1 shl MotionEvent.ACTION_POINTER_INDEX_SHIFT),
            250f to 400f, 750f to 400f)
        event(1200, 1000, MotionEvent.ACTION_UP, 250f to 400f)
        val box = view.screenBounds(word.bounds)
        assertTrue(box.width() > originalWidth)
        assertTrue(resolution > 1000)
        event(2000, 2000, MotionEvent.ACTION_DOWN, box.centerX() to box.centerY())
        event(2040, 2000, MotionEvent.ACTION_UP, box.centerX() to box.centerY())
        event(2130, 2130, MotionEvent.ACTION_DOWN, box.centerX() to box.centerY())
        event(2170, 2130, MotionEvent.ACTION_UP, box.centerX() to box.centerY())
        assertEquals(0, selected)
        view.clear()
    }
}
