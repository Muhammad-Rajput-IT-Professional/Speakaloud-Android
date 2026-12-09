package com.speakaloud.app

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.pdf.PdfRenderer
import android.os.ParcelFileDescriptor
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import com.tom_roush.pdfbox.pdmodel.PDDocument
import java.io.Closeable
import java.io.File

class PdfDocument(context: Context, file: File) : Closeable {
    private val descriptor = ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
    private val renderer = try {
        PdfRenderer(descriptor)
    } catch (error: Exception) {
        descriptor.close()
        throw error
    }
    private val document: PDDocument
    val pageCount: Int get() = renderer.pageCount

    init {
        PDFBoxResourceLoader.init(context.applicationContext)
        try {
            document = PDDocument.load(file)
        } catch (error: Exception) {
            renderer.close()
            descriptor.close()
            throw error
        }
    }

    fun text(page: Int): PdfPageText = PositionedPdfText.extract(document, page)

    fun contents(): List<Pair<String, Int>> {
        val entries = mutableListOf<Pair<String, Int>>()
        fun collect(parent: com.tom_roush.pdfbox.pdmodel.interactive.documentnavigation.outline.PDOutlineNode, depth: Int) {
            if (depth > 8 || entries.size >= 1000) return
            for (item in parent.children()) {
                if (entries.size >= 1000) break
                val destination = item.findDestinationPage(document)
                val index = if (destination == null) -1 else document.pages.indexOf(destination)
                if (index >= 0) entries += "${"  ".repeat(depth)}${item.title}" to index
                collect(item, depth + 1)
            }
        }
        document.documentCatalog.documentOutline?.let { collect(it, 0) }
        return entries
    }

    fun render(page: Int, width: Int): Bitmap = renderer.openPage(page).use {
        val targetWidth = width.coerceIn(320, 4096)
        val scale = minOf(targetWidth.toFloat() / it.width, 8192f / it.height,
            kotlin.math.sqrt(12_000_000f / (it.width.toFloat() * it.height)))
        val bitmapWidth = (it.width * scale).toInt().coerceAtLeast(1)
        val height = (it.height * scale).toInt().coerceAtLeast(1)
        Bitmap.createBitmap(bitmapWidth, height, Bitmap.Config.ARGB_8888).also { bitmap ->
            bitmap.eraseColor(Color.WHITE)
            it.render(bitmap, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
        }
    }

    override fun close() {
        try {
            document.close()
        } finally {
            try {
                renderer.close()
            } finally {
                descriptor.close()
            }
        }
    }
}
