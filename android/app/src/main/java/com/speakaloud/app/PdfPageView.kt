package com.speakaloud.app

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Path
import android.os.Bundle
import android.view.GestureDetector
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.View
import android.view.accessibility.AccessibilityNodeInfo

class PdfPageView(context: Context) : View(context) {
    var onWordDoubleTap: ((Int) -> Unit)? = null
    var onResolutionChanged: ((Int) -> Unit)? = null
    var onPageTurn: ((Int) -> Unit)? = null
    var onVisiblePageChanged: ((Int) -> Unit)? = null
    var continuous = false
        set(value) {
            if (field == value) return
            field = value
            trimPages()
            fitWidth()
        }
    var pageNumber = 0
        private set
    private data class Page(val text: PdfPageText, var image: Bitmap)
    private val pages = sortedMapOf<Int, Page>()
    var pageText = PdfPageText.EMPTY
        private set
    private var bitmap: Bitmap? = null
    private val imagePaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val highlightPaint = Paint().apply { color = Color.argb(64, 255, 195, 0) }
    private var highlighted = emptyList<PdfWord>()
    private var zoom = 1f
    private var offsetX = 0f
    private var offsetY = 0f
    private val scale: Float get() = width.toFloat().coerceAtLeast(1f) / pageText.width * zoom
    private val density get() = resources.displayMetrics.density
    private val gap get() = 12f * density
    private var touchX = 0f
    private var touchY = 0f
    private var touchTime = 0L
    private var multiplePointers = false
    private val gestures = GestureDetector(context, object : GestureDetector.SimpleOnGestureListener() {
        override fun onDown(event: MotionEvent) = true
        override fun onSingleTapConfirmed(event: MotionEvent): Boolean = performClick()
        override fun onDoubleTap(event: MotionEvent): Boolean {
            if (bitmap == null) return true
            if (continuous) selectVisiblePage(event.y)
            val word = pageText.wordAt((event.x - offsetX) / scale, (event.y - offsetY) / scale, 6f * density / scale)
            if (word != null) onWordDoubleTap?.invoke(word.start)
            return true
        }
        override fun onScroll(first: MotionEvent?, current: MotionEvent, dx: Float, dy: Float): Boolean {
            if (!pinch.isInProgress) {
                offsetX -= dx
                offsetY -= dy
                constrain()
                if (continuous) selectVisiblePage(height * 0.35f)
                invalidate()
            }
            return true
        }
    })
    private val pinch = ScaleGestureDetector(context, object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
        override fun onScale(detector: ScaleGestureDetector): Boolean {
            val old = scale
            val x = (detector.focusX - offsetX) / old
            val y = (detector.focusY - offsetY) / old
            zoom = (zoom * detector.scaleFactor).coerceIn(1f, 5f)
            offsetX = detector.focusX - x * scale
            offsetY = detector.focusY - y * scale
            constrain()
            invalidate()
            return true
        }
        override fun onScaleEnd(detector: ScaleGestureDetector) {
            onResolutionChanged?.invoke((width * zoom).toInt())
        }
    })

    init {
        setBackgroundColor(Color.rgb(38, 45, 50))
        isFocusable = true
        isClickable = true
        contentDescription = "PDF page. Double-tap a word to read from it. Pinch to zoom; drag to move around the page."
    }

    fun setPage(text: PdfPageText, image: Bitmap, number: Int = 0) {
        pageNumber = number
        pageText = text
        highlighted = emptyList()
        replaceBitmap(image)
        trimPages()
        fitWidth()
    }

    fun replaceBitmap(image: Bitmap) {
        val old = pages[pageNumber]?.image
        bitmap = image
        pages[pageNumber] = Page(pageText, image)
        if (old !== image) old?.recycle()
        invalidate()
    }

    fun hasPage(number: Int) = number in pages

    fun addPage(number: Int, text: PdfPageText, image: Bitmap) {
        if (!continuous || number == pageNumber || kotlin.math.abs(number - pageNumber) > 2) {
            image.recycle()
            return
        }
        pages.put(number, Page(text, image))?.image?.takeIf { it !== image }?.recycle()
        constrain()
        invalidate()
    }

    private fun trimPages() {
        pages.keys.filter { it != pageNumber && (!continuous || kotlin.math.abs(it - pageNumber) > 2) }
            .forEach { pages.remove(it)?.image?.recycle() }
    }

    fun clear() {
        pages.values.forEach { it.image.recycle() }
        pages.clear()
        bitmap = null
        pageText = PdfPageText.EMPTY
        highlighted = emptyList()
        invalidate()
    }

    fun fitWidth() {
        zoom = 1f
        offsetX = 0f
        offsetY = 0f
        constrain()
        invalidate()
    }

    fun highlight(start: Int, end: Int, follow: Boolean = true) {
        highlightRanges(listOf(start until end), follow)
    }

    fun highlightRanges(ranges: List<IntRange>, follow: Boolean = true) {
        highlighted = ranges.flatMap { pageText.wordsIn(it.first, it.last + 1) }.distinct().sortedBy { it.start }
        if (follow) highlighted.firstOrNull()?.bounds?.let { box ->
            val r = screenBounds(box)
            val margin = 20 * density
            if (r.top < 0 || r.bottom > height) offsetY += margin - r.top
            if (r.left < 0 || r.right > width) offsetX += margin - r.left
            constrain()
        }
        invalidate()
    }

    fun screenBounds(bounds: RectF) = RectF(bounds.left * scale + offsetX, bounds.top * scale + offsetY,
        bounds.right * scale + offsetX, bounds.bottom * scale + offsetY)

    private fun constrain() {
        val w = pageText.width * scale
        val h = pageText.height * scale
        offsetX = if (w <= width) (width - w) / 2 else offsetX.coerceIn(width - w, 0f)
        if (continuous && pages.isNotEmpty()) {
            val connected = displayedPages()
            val top = pageTop(connected.keys.first())
            val last = connected.keys.last()
            val bottom = pageTop(last) + pageHeight(last)
            offsetY = if (bottom - top <= height) (height - bottom - top) / 2
                else offsetY.coerceIn(height - bottom, -top)
        } else {
            offsetY = if (h <= height) (height - h) / 2 else offsetY.coerceIn(height - h, 0f)
        }
    }

    private fun pageHeight(number: Int): Float = pages[number]?.text?.let { width * zoom * it.height / it.width } ?: 0f

    private fun displayedPages(): Map<Int, Page> {
        var first = pageNumber
        var last = pageNumber
        if (continuous) {
            while (first - 1 in pages) first--
            while (last + 1 in pages) last++
        }
        return pages.filterKeys { it in first..last }
    }

    private fun pageTop(number: Int): Float = when {
        number > pageNumber -> (pageNumber until number).sumOf { (pageHeight(it) + gap).toDouble() }.toFloat()
        number < pageNumber -> -(number until pageNumber).sumOf { (pageHeight(it) + gap).toDouble() }.toFloat()
        else -> 0f
    }

    private fun selectVisiblePage(y: Float) {
        val selected = displayedPages().keys.firstOrNull {
            val top = offsetY + pageTop(it)
            y >= top && y < top + pageHeight(it)
        } ?: return
        if (selected == pageNumber) return
        offsetY += pageTop(selected)
        pageNumber = selected
        pageText = pages.getValue(selected).text
        bitmap = pages.getValue(selected).image
        highlighted = emptyList()
        trimPages()
        onVisiblePageChanged?.invoke(selected)
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        if (oldw > 0) {
            offsetX *= w.toFloat() / oldw
            offsetY *= w.toFloat() / oldw
        }
        constrain()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        if (bitmap == null) return
        val visible = displayedPages()
        visible.forEach { (number, page) ->
            val top = offsetY + pageTop(number)
            val h = pageHeight(number)
            if (top >= height || top + h <= 0) return@forEach
            canvas.save()
            canvas.translate(offsetX, top)
            val pageScale = width * zoom / page.text.width
            canvas.scale(pageScale, pageScale)
            canvas.drawBitmap(page.image, null, RectF(0f, 0f, page.text.width, page.text.height), imagePaint)
            if (number == pageNumber) {
                val path = Path()
                highlighted.forEach { path.addRect(it.bounds, Path.Direction.CW) }
                canvas.drawPath(path, highlightPaint)
            }
            canvas.restore()
        }
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        parent?.requestDisallowInterceptTouchEvent(true)
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                touchX = event.x
                touchY = event.y
                touchTime = event.eventTime
                multiplePointers = false
            }
            MotionEvent.ACTION_POINTER_DOWN -> multiplePointers = true
        }
        pinch.onTouchEvent(event)
        gestures.onTouchEvent(event)
        if (event.actionMasked == MotionEvent.ACTION_UP && !continuous && !multiplePointers && zoom <= 1.01f) {
            val dy = event.y - touchY
            val dx = event.x - touchX
            if (kotlin.math.abs(dy) >= maxOf(96f * density, height * 0.32f) &&
                kotlin.math.abs(dy) > kotlin.math.abs(dx) * 1.5f && event.eventTime - touchTime < 900
            ) onPageTurn?.invoke(if (dy < 0) 1 else -1)
        }
        return true
    }

    override fun performClick(): Boolean {
        super.performClick()
        return true
    }

    override fun onGenericMotionEvent(event: MotionEvent): Boolean {
        if (event.action == MotionEvent.ACTION_SCROLL) {
            offsetY += event.getAxisValue(MotionEvent.AXIS_VSCROLL) * 64 * density
            offsetX += event.getAxisValue(MotionEvent.AXIS_HSCROLL) * 64 * density
            constrain()
            if (continuous) selectVisiblePage(height * 0.35f)
            invalidate()
            return true
        }
        return super.onGenericMotionEvent(event)
    }

    override fun onInitializeAccessibilityNodeInfo(info: AccessibilityNodeInfo) {
        super.onInitializeAccessibilityNodeInfo(info)
        info.isScrollable = pageText.height * scale > height || (continuous && displayedPages().size > 1)
        info.addAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_FORWARD)
        info.addAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_BACKWARD)
    }

    override fun performAccessibilityAction(action: Int, arguments: Bundle?): Boolean {
        if (action == AccessibilityNodeInfo.ACTION_SCROLL_FORWARD || action == AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD) {
            offsetY += height * 0.8f * if (action == AccessibilityNodeInfo.ACTION_SCROLL_FORWARD) -1 else 1
            constrain()
            if (continuous) selectVisiblePage(height * 0.35f)
            invalidate()
            return true
        }
        return super.performAccessibilityAction(action, arguments)
    }
}
