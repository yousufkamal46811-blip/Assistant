package com.example

import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import android.util.TypedValue
import android.view.GestureDetector
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.View
import android.view.animation.DecelerateInterpolator
import kotlin.math.max
import kotlin.math.min

/**
 * Seamless Google-Lens-style 5x zoomable canvas:
 * - Zero hardcoded dark boxes or cyan/teal border strokes!
 * - Paints local 7px horizontal background slices (sampled from the original screenshot)
 *   with a soft 3dp rounded edge so original foreign glyphs vanish into the exact bubble/page color.
 * - Automatic high-contrast ink color + binary-search auto-fit StaticLayout (9sp..19sp).
 */
class ZoomableTranslateCanvasView(
    context: Context,
    private val screenshot: Bitmap,
    private val onSingleBlockTap: (DetectedTextBlock) -> Unit,
    private val onEmptySpaceTap: () -> Unit,
    private val onMultiSelectionChanged: (Int) -> Unit,
    private val onZoomChanged: (Float) -> Unit
) : View(context) {

    private val density = context.resources.displayMetrics.density
    private fun dpF(value: Float): Float = value * density
    private fun spF(value: Float): Float = TypedValue.applyDimension(
        TypedValue.COMPLEX_UNIT_SP,
        value,
        resources.displayMetrics
    )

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
    private var glowAlpha = 0.65f
    private var glowAnimator: ValueAnimator? = null

    private val minScale = 1.0f
    private val maxScale = 5.0f

    // Reusable drawing objects
    private val bitmapPaint = Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG)
    private val sliceFillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }
    private val loadingBorderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = dpF(3.5f)
    }
    // Highlight paints used ONLY on active tap / multi-select (never on normal translated text!)
    private val activeTapHighlightFill = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = Color.parseColor("#2A00E5C0")
    }
    private val activeTapHighlightStroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        color = Color.parseColor("#AA00E5C0")
    }
    private val multiSelectedFillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = Color.parseColor("#33F59E0B")
    }
    private val multiSelectedStrokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        color = Color.parseColor("#EEF59E0B")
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
        typeface = Typeface.create(Typeface.DEFAULT, Typeface.NORMAL)
    }

    private val renderedBoxes = mutableListOf<Pair<RectF, DetectedTextBlock>>()
    private val contentDestRect = RectF()
    private val clipPath = Path()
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
                // Tapping empty wallpaper toggles hiding/showing overlay toolbars
                onEmptySpaceTap()
                return true
            }
        }
    )

    fun startGlow() {
        glowAnimator?.cancel()
        isLoading = true
        glowAnimator = ValueAnimator.ofFloat(0.28f, 0.90f).apply {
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
        invalidate()
    }

    fun setBlocks(newBlocks: List<DetectedTextBlock>) {
        blocks = newBlocks
        invalidate()
    }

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

        // Transform canvas: original wallpaper + seamless local fills + crisp vector text up to 500%!
        canvas.save()
        canvas.translate(transX, transY)
        canvas.scale(currentScale, currentScale)

        contentDestRect.set(0f, 0f, w, h)
        canvas.drawBitmap(screenshot, null, contentDestRect, bitmapPaint)

        renderedBoxes.clear()
        val scaleX = w / max(1, screenshot.width).toFloat()
        val scaleY = h / max(1, screenshot.height).toFloat()
        val cornerRadius = dpF(3f)
        val padX = dpF(2f)
        val padY = dpF(1.5f)
        val showTranslations = displayMode != LANG_ORIGINAL
        val selectedOrderMap = multiSelectedIds.withIndex().associate { (i, id) -> id to (i + 1) }

        val minFontPx = spF(9f)
        val maxFontPx = spF(19f)

        for (block in blocks) {
            val rLeft = (block.bounds.left * scaleX - padX).coerceIn(0f, w - 4f)
            val rTop = (block.bounds.top * scaleY - padY).coerceIn(0f, h - 4f)
            val rRight = (block.bounds.right * scaleX + padX).coerceIn(rLeft + 16f, w)
            val rBottom = (block.bounds.bottom * scaleY + padY).coerceIn(rTop + 12f, h)
            val boxRect = RectF(rLeft, rTop, rRight, rBottom)
            renderedBoxes.add(boxRect to block)

            if (!showTranslations) {
                // Still show selection highlight if user tapped/multi-selected in Original mode
                drawSelectionHighlightIfNeeded(
                    canvas,
                    boxRect,
                    cornerRadius,
                    isSingleSelected = selectedBlockId == block.id,
                    multiIndex = selectedOrderMap[block.id]
                )
                continue
            }

            // Skip drawing un-translated placeholders while actively loading first pass
            if (isLoading && !block.translations.containsKey(displayMode)) {
                continue
            }

            val style = block.visualStyle
            val displayText = block.textFor(displayMode)

            // 1. Paint seamless local background slices (ZERO border stroke!)
            clipPath.reset()
            clipPath.addRoundRect(boxRect, cornerRadius, cornerRadius, Path.Direction.CW)
            canvas.save()
            canvas.clipPath(clipPath)

            val slices = style.sliceColors
            if (slices.isNotEmpty()) {
                val sliceH = boxRect.height() / slices.size.toFloat()
                for (i in slices.indices) {
                    sliceFillPaint.color = slices[i]
                    val syTop = boxRect.top + i * sliceH
                    // Tiny 0.6px overlap prevents hairline anti-alias seams between adjacent strips
                    val syBottom = if (i == slices.lastIndex) boxRect.bottom else syTop + sliceH + 0.6f
                    canvas.drawRect(boxRect.left, syTop, boxRect.right, syBottom, sliceFillPaint)
                }
            } else {
                sliceFillPaint.color = style.dominantBgColor
                canvas.drawRect(boxRect, sliceFillPaint)
            }
            canvas.restore()

            // 2. Binary-search font size strictly within 9sp..19sp to fit inside native bubble bounds
            val availW = max(12f, boxRect.width() - dpF(2.5f)).toInt()
            val availH = max(10f, boxRect.height() - dpF(1f))
            textPaint.color = style.textColor

            val fitLayout = fitTextBinarySearch(
                text = displayText,
                availWidth = availW,
                availHeight = availH,
                minPx = minFontPx,
                maxPx = maxFontPx
            )

            canvas.save()
            canvas.clipPath(clipPath)
            val textY = boxRect.top + max(0f, (boxRect.height() - fitLayout.height) / 2f)
            canvas.translate(boxRect.left + dpF(1.25f), textY)
            fitLayout.draw(canvas)
            canvas.restore()

            // 3. Draw subtle highlight ONLY while actively tapped or multi-selected
            drawSelectionHighlightIfNeeded(
                canvas,
                boxRect,
                cornerRadius,
                isSingleSelected = selectedBlockId == block.id,
                multiIndex = selectedOrderMap[block.id]
            )
        }

        canvas.restore()

        // Show subtle animated border ONLY while actively translating
        if (isLoading) {
            loadingBorderPaint.alpha = (glowAlpha * 255).toInt().coerceIn(32, 240)
            loadingBorderPaint.shader = LinearGradient(
                0f, 0f, w, h,
                intArrayOf(
                    Color.parseColor("#FF00E5C0"),
                    Color.parseColor("#FF4DA3FF"),
                    Color.parseColor("#FF00E5C0")
                ),
                null,
                Shader.TileMode.CLAMP
            )
            val inset = dpF(2f)
            tempRect.set(inset, inset, w - inset, h - inset)
            canvas.drawRoundRect(tempRect, dpF(16f), dpF(16f), loadingBorderPaint)
        }
    }

    private fun drawSelectionHighlightIfNeeded(
        canvas: Canvas,
        boxRect: RectF,
        cornerRadius: Float,
        isSingleSelected: Boolean,
        multiIndex: Int?
    ) {
        if (multiIndex != null) {
            multiSelectedStrokePaint.strokeWidth = dpF(1.8f) / max(1f, currentScale * 0.6f)
            canvas.drawRoundRect(boxRect, cornerRadius, cornerRadius, multiSelectedFillPaint)
            canvas.drawRoundRect(boxRect, cornerRadius, cornerRadius, multiSelectedStrokePaint)

            val badgeRadius = dpF(8.5f) / max(1f, currentScale * 0.5f)
            val cx = boxRect.left + badgeRadius * 0.45f
            val cy = boxRect.top + badgeRadius * 0.45f
            canvas.drawCircle(cx, cy, badgeRadius, badgeFillPaint)
            badgeTextPaint.textSize = badgeRadius * 1.25f
            val fm = badgeTextPaint.fontMetrics
            val baseline = cy - (fm.ascent + fm.descent) / 2f
            canvas.drawText(multiIndex.toString(), cx, baseline, badgeTextPaint)
        } else if (isSingleSelected) {
            activeTapHighlightStroke.strokeWidth = dpF(1.6f) / max(1f, currentScale * 0.6f)
            canvas.drawRoundRect(boxRect, cornerRadius, cornerRadius, activeTapHighlightFill)
            canvas.drawRoundRect(boxRect, cornerRadius, cornerRadius, activeTapHighlightStroke)
        }
    }

    private fun fitTextBinarySearch(
        text: String,
        availWidth: Int,
        availHeight: Float,
        minPx: Float,
        maxPx: Float
    ): StaticLayout {
        // Estimate a sensible ceiling so short single-row labels never balloon into giant headers
        val singleRowCap = min(maxPx, max(minPx, availHeight * 0.80f))
        var low = minPx
        var high = if (text.length <= 24 && availHeight < spF(42f)) singleRowCap else maxPx
        if (high < low) high = low

        var bestLayout = buildLayout(text, availWidth, low)
        if (bestLayout.height > availHeight) {
            return bestLayout
        }

        repeat(7) {
            val mid = (low + high) / 2f
            val candidate = buildLayout(text, availWidth, mid)
            if (candidate.height <= availHeight + dpF(1.5f)) {
                bestLayout = candidate
                low = mid
            } else {
                high = mid
            }
        }
        return bestLayout
    }

    private fun buildLayout(text: String, widthPx: Int, textSizePx: Float): StaticLayout {
        textPaint.textSize = textSizePx
        return StaticLayout.Builder.obtain(
            text,
            0,
            text.length,
            textPaint,
            widthPx.coerceAtLeast(10)
        )
            .setAlignment(Layout.Alignment.ALIGN_NORMAL)
            .setIncludePad(false)
            .setLineSpacing(0f, 1.04f)
            .build()
    }
}
