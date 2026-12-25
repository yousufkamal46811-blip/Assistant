package com.example

import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import android.view.GestureDetector
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.View
import android.view.animation.DecelerateInterpolator
import kotlin.math.max
import kotlin.math.min

class ZoomableTranslateCanvasView(
    context: Context,
    private val screenshot: Bitmap,
    private val onSingleBlockTap: (DetectedTextBlock) -> Unit,
    private val onMultiSelectionChanged: (Int) -> Unit,
    private val onZoomChanged: (Float) -> Unit
) : View(context) {

    private val density = context.resources.displayMetrics.density
    private fun dpF(value: Float): Float = value * density

    private var blocks: List<DetectedTextBlock> = emptyList()
    private var displayMode: String = LANG_BANGLA
    private var isLoading: Boolean = true
    private var selectedBlockId: Int? = null
    private var multiSelectMode: Boolean = false
    private val multiSelectedIds = LinkedHashSet<Int>()

    // Transform state (preserved seamlessly across bn/en/orig switches!)
    private var currentScale = 1.0f
    private var transX = 0f
    private var transY = 0f
    private var zoomAnimator: ValueAnimator? = null
    private var glowAlpha = 0.7f
    private var glowAnimator: ValueAnimator? = null

    private val minScale = 1.0f
    private val maxScale = 5.0f

    // Reusable drawing objects
    private val bitmapPaint = Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG)
    private val dimPaint = Paint().apply { color = Color.parseColor("#32000000") }
    private val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = dpF(4f)
    }
    private val boxFillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = Color.parseColor("#EB0B1429")
    }
    private val boxStrokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = dpF(1.0f)
        color = Color.parseColor("#8800E5C0")
    }
    private val englishBoxStrokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = dpF(1.0f)
        color = Color.parseColor("#994DA3FF")
    }
    private val selectedStrokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = dpF(2.2f)
        color = Color.parseColor("#FF00E5C0")
    }
    private val multiSelectedFillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = Color.parseColor("#F0083847")
    }
    private val multiSelectedStrokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = dpF(2.2f)
        color = Color.parseColor("#FFF59E0B")
    }
    private val badgeFillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = Color.parseColor("#FFF59E0B")
    }
    private val badgeTextPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.SUBPIXEL_TEXT_FLAG).apply {
        color = Color.parseColor("#FF070C18")
        typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        textAlign = Paint.Align.CENTER
    }
    private val textPaint = TextPaint(Paint.ANTI_ALIAS_FLAG or Paint.SUBPIXEL_TEXT_FLAG).apply {
        color = Color.WHITE
        typeface = Typeface.create(Typeface.DEFAULT, Typeface.NORMAL)
    }

    private val renderedBoxes = mutableListOf<Pair<RectF, DetectedTextBlock>>()
    private val contentDestRect = RectF()
    private val tempRect = RectF()

    private val scaleGestureDetector = ScaleGestureDetector(
        context,
        object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
            override fun onScale(detector: ScaleGestureDetector): Boolean {
                zoomAnimator?.cancel()
                val prevScale = currentScale
                val newScale = (currentScale * detector.scaleFactor).coerceIn(minScale, maxScale)
                val appliedFactor = newScale / prevScale
                val focusX = detector.focusX
                val focusY = detector.focusY
                transX = focusX - (focusX - transX) * appliedFactor
                transY = focusY - (focusY - transY) * appliedFactor
                currentScale = newScale
                clampTranslation()
                onZoomChanged(currentScale)
                invalidate()
                return true
            }
        }
    )

    private val gestureDetector = GestureDetector(
        context,
        object : GestureDetector.SimpleOnGestureListener() {
            override fun onDown(e: MotionEvent): Boolean = true

            override fun onScroll(
                e1: MotionEvent?,
                e2: MotionEvent,
                distanceX: Float,
                distanceY: Float
            ): Boolean {
                if (currentScale > 1.001f) {
                    zoomAnimator?.cancel()
                    transX -= distanceX
                    transY -= distanceY
                    clampTranslation()
                    invalidate()
                    return true
                }
                return false
            }

            override fun onDoubleTap(e: MotionEvent): Boolean {
                val targetScale = if (currentScale > 1.3f) 1.0f else 2.6f
                animateZoomTo(targetScale, e.x, e.y)
                return true
            }

            override fun onSingleTapConfirmed(e: MotionEvent): Boolean {
                val contentX = (e.x - transX) / currentScale
                val contentY = (e.y - transY) / currentScale
                val hit = renderedBoxes.lastOrNull { (rect, _) -> rect.contains(contentX, contentY) }
                if (hit != null) {
                    val block = hit.second
                    if (multiSelectMode) {
                        if (multiSelectedIds.contains(block.id)) {
                            multiSelectedIds.remove(block.id)
                        } else {
                            multiSelectedIds.add(block.id)
                        }
                        onMultiSelectionChanged(multiSelectedIds.size)
                        invalidate()
                    } else {
                        selectedBlockId = block.id
                        invalidate()
                        onSingleBlockTap(block)
                    }
                    return true
                }
                return false
            }
        }
    )

    fun startGlow() {
        glowAnimator?.cancel()
        isLoading = true
        glowAnimator = ValueAnimator.ofFloat(0.35f, 1.0f).apply {
            duration = 850L
            repeatMode = ValueAnimator.REVERSE
            repeatCount = ValueAnimator.INFINITE
            addUpdateListener {
                glowAlpha = it.animatedValue as Float
                invalidate()
            }
            start()
        }
    }

    fun stopGlow() {
        glowAnimator?.cancel()
        glowAnimator = null
        isLoading = false
        glowAlpha = 0.22f
        invalidate()
    }

    fun setBlocks(newBlocks: List<DetectedTextBlock>) {
        blocks = newBlocks
        invalidate()
    }

    /**
     * Switches display language mode ("bn", "en", "orig") while strictly preserving zoom and pan.
     */
    fun setDisplayMode(mode: String) {
        displayMode = mode
        invalidate()
    }

    fun clearSelectedHighlight() {
        selectedBlockId = null
        invalidate()
    }

    fun setMultiSelectMode(enabled: Boolean) {
        multiSelectMode = enabled
        if (!enabled) {
            multiSelectedIds.clear()
            onMultiSelectionChanged(0)
        }
        invalidate()
    }

    fun isMultiSelectMode(): Boolean = multiSelectMode

    fun getSelectedMultiBlocks(): List<DetectedTextBlock> =
        multiSelectedIds.mapNotNull { id -> blocks.firstOrNull { it.id == id } }

    fun getCurrentScale(): Float = currentScale

    fun zoomIn() {
        val next = (currentScale * 1.45f).coerceAtMost(maxScale)
        animateZoomTo(next, width / 2f, height / 2f)
    }

    fun zoomOut() {
        val next = (currentScale / 1.45f).coerceAtLeast(minScale)
        animateZoomTo(next, width / 2f, height / 2f)
    }

    fun resetZoom() {
        animateZoomTo(1.0f, width / 2f, height / 2f)
    }

    private fun animateZoomTo(targetScale: Float, focusX: Float, focusY: Float) {
        zoomAnimator?.cancel()
        val startScale = currentScale
        val startX = transX
        val startY = transY

        val ratio = targetScale / max(0.01f, startScale)
        val rawTargetX = if (targetScale <= 1.001f) 0f else focusX - (focusX - startX) * ratio
        val rawTargetY = if (targetScale <= 1.001f) 0f else focusY - (focusY - startY) * ratio

        val minX = min(0f, width - width * targetScale)
        val minY = min(0f, height - height * targetScale)
        val targetX = rawTargetX.coerceIn(minX, 0f)
        val targetY = rawTargetY.coerceIn(minY, 0f)

        zoomAnimator = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 220L
            interpolator = DecelerateInterpolator()
            addUpdateListener { anim ->
                val t = anim.animatedValue as Float
                currentScale = startScale + (targetScale - startScale) * t
                transX = startX + (targetX - startX) * t
                transY = startY + (targetY - startY) * t
                clampTranslation()
                onZoomChanged(currentScale)
                invalidate()
            }
            start()
        }
    }

    private fun clampTranslation() {
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return
        val minX = min(0f, w - w * currentScale)
        val minY = min(0f, h - h * currentScale)
        transX = transX.coerceIn(minX, 0f)
        transY = transY.coerceIn(minY, 0f)
    }

    override fun onDetachedFromWindow() {
        zoomAnimator?.cancel()
        glowAnimator?.cancel()
        super.onDetachedFromWindow()
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean {
        scaleGestureDetector.onTouchEvent(event)
        gestureDetector.onTouchEvent(event)
        return true
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f || screenshot.isRecycled) return

        // Transform canvas: screenshot + vector StaticLayout text stay crystal-sharp up to 500%!
        canvas.save()
        canvas.translate(transX, transY)
        canvas.scale(currentScale, currentScale)

        contentDestRect.set(0f, 0f, w, h)
        canvas.drawBitmap(screenshot, null, contentDestRect, bitmapPaint)

        if (displayMode != LANG_ORIGINAL) {
            canvas.drawRect(contentDestRect, dimPaint)
        }

        renderedBoxes.clear()
        val scaleX = w / max(1, screenshot.width).toFloat()
        val scaleY = h / max(1, screenshot.height).toFloat()
        val padX = dpF(3.5f)
        val padY = dpF(1.5f)

        val showBoxes = displayMode != LANG_ORIGINAL
        val strokePaintForMode =
            if (displayMode == LANG_ENGLISH) englishBoxStrokePaint else boxStrokePaint
        val selectedOrderMap = multiSelectedIds.withIndex().associate { (i, id) -> id to (i + 1) }

        for (block in blocks) {
            val rLeft = (block.bounds.left * scaleX - padX).coerceIn(0f, w - 8f)
            val rTop = (block.bounds.top * scaleY - padY).coerceIn(0f, h - 8f)
            val rRight = (block.bounds.right * scaleX + padX).coerceIn(rLeft + 22f, w)
            val rBottom = (block.bounds.bottom * scaleY + padY).coerceIn(rTop + 16f, h)
            val boxRect = RectF(rLeft, rTop, rRight, rBottom)

            if (!showBoxes) {
                renderedBoxes.add(boxRect to block)
                continue
            }

            val displayText = block.textFor(displayMode)
            val boxWidth = max(20f, boxRect.width() - dpF(5f))
            val boxHeight = max(14f, boxRect.height() - dpF(2.5f))

            var fontSizePx = min(max(boxHeight * 0.68f, dpF(8.5f)), dpF(18f))
            var layout: StaticLayout? = null
            while (fontSizePx >= dpF(7.2f)) {
                textPaint.textSize = fontSizePx
                val candidate = StaticLayout.Builder.obtain(
                    displayText,
                    0,
                    displayText.length,
                    textPaint,
                    boxWidth.toInt()
                )
                    .setAlignment(Layout.Alignment.ALIGN_NORMAL)
                    .setIncludePad(false)
                    .setLineSpacing(0f, 1.0f)
                    .build()
                layout = candidate
                if (candidate.height <= boxHeight + dpF(5f)) break
                fontSizePx -= dpF(0.9f)
            }

            val finalLayout = layout ?: continue
            val renderedHeight = max(boxRect.height(), finalLayout.height + dpF(5f))
            val drawBox = RectF(
                boxRect.left,
                boxRect.top,
                boxRect.right,
                min(h - dpF(3f), boxRect.top + renderedHeight)
            )
            renderedBoxes.add(drawBox to block)

            val multiIndex = selectedOrderMap[block.id]
            val isSingleSelected = selectedBlockId == block.id

            val fill = if (multiIndex != null) multiSelectedFillPaint else boxFillPaint
            val stroke = when {
                multiIndex != null -> multiSelectedStrokePaint
                isSingleSelected -> selectedStrokePaint
                else -> strokePaintForMode
            }
            // Keep strokes visually crisp when zoomed in
            val baseStrokeWidth = when {
                multiIndex != null -> dpF(2.0f)
                isSingleSelected -> dpF(2.0f)
                else -> dpF(0.9f)
            }
            stroke.strokeWidth = baseStrokeWidth / max(1f, currentScale * 0.65f)

            canvas.drawRoundRect(drawBox, dpF(5.5f), dpF(5.5f), fill)
            canvas.drawRoundRect(drawBox, dpF(5.5f), dpF(5.5f), stroke)

            canvas.save()
            canvas.clipRect(drawBox)
            val textY = drawBox.top + max(dpF(1.5f), (drawBox.height() - finalLayout.height) / 2f)
            canvas.translate(drawBox.left + dpF(2.5f), textY)
            finalLayout.draw(canvas)
            canvas.restore()

            // Numbered badge in multi-line selection mode
            if (multiIndex != null) {
                val badgeRadius = dpF(9f) / max(1f, currentScale * 0.5f)
                val cx = drawBox.left + badgeRadius * 0.35f
                val cy = drawBox.top + badgeRadius * 0.35f
                canvas.drawCircle(cx, cy, badgeRadius, badgeFillPaint)
                badgeTextPaint.textSize = badgeRadius * 1.25f
                val fm = badgeTextPaint.fontMetrics
                val baseline = cy - (fm.ascent + fm.descent) / 2f
                canvas.drawText(multiIndex.toString(), cx, baseline, badgeTextPaint)
            }
        }

        canvas.restore()

        // Screen-space glowing border around viewport
        if (isLoading || displayMode != LANG_ORIGINAL) {
            borderPaint.alpha = (glowAlpha * 255).toInt().coerceIn(32, 255)
            borderPaint.shader = LinearGradient(
                0f, 0f, w, h,
                if (displayMode == LANG_ENGLISH) {
                    intArrayOf(
                        Color.parseColor("#FF4DA3FF"),
                        Color.parseColor("#FF00E5C0"),
                        Color.parseColor("#FF4DA3FF")
                    )
                } else {
                    intArrayOf(
                        Color.parseColor("#FF00E5C0"),
                        Color.parseColor("#FF4DA3FF"),
                        Color.parseColor("#FF00E5C0")
                    )
                },
                null,
                Shader.TileMode.CLAMP
            )
            val inset = dpF(2f)
            tempRect.set(inset, inset, w - inset, h - inset)
            canvas.drawRoundRect(tempRect, dpF(16f), dpF(16f), borderPaint)
        }
    }
}
