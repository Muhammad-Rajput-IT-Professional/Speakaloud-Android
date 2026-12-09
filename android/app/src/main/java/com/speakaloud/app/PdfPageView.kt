package com.speakaloud.app

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.os.Bundle
import android.view.GestureDetector
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.View
import android.view.accessibility.AccessibilityNodeInfo

class PdfPageView(context: Context) : View(context) {
    var onWordDoubleTap: ((Int) -> Unit)? = null
    var onResolutionChanged: ((Int) -> Unit)? = null
    var pageText = PdfPageText.EMPTY
        private set
    private var bitmap: Bitmap? = null
    private val imagePaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val highlightPaint = Paint().apply { color = Color.argb(105, 255, 195, 0) }
    private var highlighted = emptyList<PdfWord>()
    private var zoom = 1f
    private var offsetX = 0f
    private var offsetY = 0f
    private val scale: Float get() = width.toFloat().coerceAtLeast(1f) / pageText.width * zoom
    private val density get() = resources.displayMetrics.density
    private val gestures = GestureDetector(context, object : GestureDetector.SimpleOnGestureListener() {
        override fun onDown(event: MotionEvent) = true
        override fun onSingleTapConfirmed(event: MotionEvent): Boolean = performClick()
        override fun onDoubleTap(event: MotionEvent): Boolean {
            if (bitmap == null) return true
            val word = pageText.wordAt((event.x - offsetX) / scale, (event.y - offsetY) / scale, 6f * density / scale)
            if (word != null) onWordDoubleTap?.invoke(word.start)
            return true
        }
        override fun onScroll(first: MotionEvent?, current: MotionEvent, dx: Float, dy: Float): Boolean {
            if (!pinch.isInProgress) {
                offsetX -= dx
                offsetY -= dy
                constrain()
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

    fun setPage(text: PdfPageText, image: Bitmap) {
        pageText = text
        highlighted = emptyList()
        replaceBitmap(image)
        fitWidth()
    }

    fun replaceBitmap(image: Bitmap) {
        val old = bitmap
        bitmap = image
        if (old !== image) old?.recycle()
        invalidate()
    }

    fun clear() {
        bitmap?.recycle()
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
        offsetY = if (h <= height) (height - h) / 2 else offsetY.coerceIn(height - h, 0f)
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
        val image = bitmap ?: return
        canvas.save()
        canvas.translate(offsetX, offsetY)
        canvas.scale(scale, scale)
        canvas.drawBitmap(image, null, RectF(0f, 0f, pageText.width, pageText.height), imagePaint)
        highlighted.forEach { canvas.drawRect(it.bounds, highlightPaint) }
        canvas.restore()
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        parent?.requestDisallowInterceptTouchEvent(true)
        pinch.onTouchEvent(event)
        gestures.onTouchEvent(event)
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
            invalidate()
            return true
        }
        return super.onGenericMotionEvent(event)
    }

    override fun onInitializeAccessibilityNodeInfo(info: AccessibilityNodeInfo) {
        super.onInitializeAccessibilityNodeInfo(info)
        info.isScrollable = pageText.height * scale > height
        info.addAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_FORWARD)
        info.addAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_BACKWARD)
    }

    override fun performAccessibilityAction(action: Int, arguments: Bundle?): Boolean {
        if (action == AccessibilityNodeInfo.ACTION_SCROLL_FORWARD || action == AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD) {
            offsetY += height * 0.8f * if (action == AccessibilityNodeInfo.ACTION_SCROLL_FORWARD) -1 else 1
            constrain()
            invalidate()
            return true
        }
        return super.performAccessibilityAction(action, arguments)
    }
}
