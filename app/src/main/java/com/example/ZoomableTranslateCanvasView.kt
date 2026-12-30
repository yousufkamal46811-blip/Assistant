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
import android.graphics.Rect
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
 * Exact Google-Lens / Circle-to-Search two-pass 5x zoomable canvas:
 * - Skips unchanged text & untranslated brand names (e.g. "bKash", "YouTube", "Pinterest").
 * - Pass 1: Per-line interpolated background patch erases original glyphs seamlessly into
 *           the exact bubble/page/wallpaper gradient without covering icons or logos.
 * - Pass 2: Snug per-rendered-line rounded pills (corner 4dp, alpha 242, zero border stroke!)
 *           + matched original ink color + crisp vector StaticLayout text.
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

    private var currentScale = 1.0f
    private var transX = 0f
    private var transY = 0f
    private var zoomAnimator: ValueAnimator? = null
    private var glowAlpha = 0.65f
    private var glowAnimator: ValueAnimator? = null

    private val minScale = 1.0f
    private val maxScale = 5.0f

    private val bitmapPaint = Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG)
    private val inpaintPaint = Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG).apply {
        isFilterBitmap = true
    }
    private val pillFillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }
    private val loadingBorderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = dpF(3f)
    }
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
    private val patchDestRect = RectF()
    private val pillRect = RectF()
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
                onEmptySpaceTap()
                return true
            }
        }
    )

    fun startGlow() {
        glowAnimator?.cancel()
        isLoading = true
        glowAnimator = ValueAnimator.ofFloat(0.28f, 0.85f).apply {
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

    fun getVisibleScreenshotRect(): Rect {
        val w = width.toFloat().coerceAtLeast(1f)
        val h = height.toFloat().coerceAtLeast(1f)
        val scaleX = screenshot.width.toFloat() / w
        val scaleY = screenshot.height.toFloat() / h

        val visViewLeft = (-transX / currentScale).coerceIn(0f, w)
        val visViewTop = (-transY / currentScale).coerceIn(0f, h)
        val visViewRight = ((w - transX) / currentScale).coerceIn(visViewLeft + 1f, w)
        val visViewBottom = ((h - transY) / currentScale).coerceIn(visViewTop + 1f, h)

        return Rect(
            (visViewLeft * scaleX).toInt().coerceIn(0, max(0, screenshot.width - 2)),
            (visViewTop * scaleY).toInt().coerceIn(0, max(0, screenshot.height - 2)),
            (visViewRight * scaleX).toInt().coerceIn(2, max(2, screenshot.width)),
            (visViewBottom * scaleY).toInt().coerceIn(2, max(2, screenshot.height))
        )
    }

    fun zoomIn() {
        animateZoomTo((currentScale * 1.45f).coerceAtMost(maxScale), width / 2f, height / 2f)
    }

    fun zoomOut() {
        animateZoomTo((currentScale / 1.45f).coerceAtLeast(minScale), width / 2f, height / 2f)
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

        canvas.save()
        canvas.translate(transX, transY)
        canvas.scale(currentScale, currentScale)

        contentDestRect.set(0f, 0f, w, h)
        canvas.drawBitmap(screenshot, null, contentDestRect, bitmapPaint)

        renderedBoxes.clear()
        val scaleX = w / max(1, screenshot.width).toFloat()
        val scaleY = h / max(1, screenshot.height).toFloat()
        val showTranslations = displayMode != LANG_ORIGINAL
        val selectedOrderMap = multiSelectedIds.withIndex().associate { (i, id) -> id to (i + 1) }

        val inpaintRadius = dpF(3f)
        val pillRadius = dpF(4f)
        val pillPadX = dpF(3.5f)
        val pillPadY = dpF(0.5f)
        val minWordLabelPx = spF(8.5f)
        val minParagraphPx = spF(8.8f)

        for (block in blocks) {
            val bLeft = (block.bounds.left * scaleX).coerceIn(0f, w - 4f)
            val bTop = (block.bounds.top * scaleY).coerceIn(0f, h - 4f)
            val bRight = (block.bounds.right * scaleX).coerceIn(bLeft + 10f, w)
            val bBottom = (block.bounds.bottom * scaleY).coerceIn(bTop + 8f, h)
            val hitRect = RectF(bLeft, bTop, bRight, bBottom)
            renderedBoxes.add(hitRect to block)

            if (!showTranslations) {
                drawSelectionHighlightIfNeeded(
                    canvas, hitRect, inpaintRadius,
                    isSingleSelected = selectedBlockId == block.id,
                    multiIndex = selectedOrderMap[block.id]
                )
                continue
            }

            // Skip blocks still awaiting initial translation
            if (isLoading && !block.translations.containsKey(displayMode)) continue

            val translatedText = block.textFor(displayMode).trim()

            // Leave unchanged text & Latin brand names (e.g., YouTube, bKash, Pinterest) completely untouched!
            if (shouldSkipVisualOverpaint(block.originalText, translatedText, displayMode)) {
                drawSelectionHighlightIfNeeded(
                    canvas, hitRect, inpaintRadius,
                    isSingleSelected = selectedBlockId == block.id,
                    multiIndex = selectedOrderMap[block.id]
                )
                continue
            }

            val style = block.visualStyle

            // -----------------------------------------------------------------
            // PASS 1: Seamless Per-Line Glyph Erasure (interpolated background patches)
            // -----------------------------------------------------------------
            for (patch in style.linePatches) {
                if (patch.patchBitmap.isRecycled) continue
                val pl = (patch.rect.left * scaleX).coerceIn(0f, w - 2f)
                val pt = (patch.rect.top * scaleY).coerceIn(0f, h - 2f)
                val pr = (patch.rect.right * scaleX).coerceIn(pl + 4f, w)
                val pb = (patch.rect.bottom * scaleY).coerceIn(pt + 4f, h)
                patchDestRect.set(pl, pt, pr, pb)

                clipPath.reset()
                clipPath.addRoundRect(patchDestRect, inpaintRadius, inpaintRadius, Path.Direction.CW)
                canvas.save()
                canvas.clipPath(clipPath)
                canvas.drawBitmap(patch.patchBitmap, null, patchDestRect, inpaintPaint)
                canvas.restore()
            }

            // -----------------------------------------------------------------
            // PASS 2: Snug Per-Rendered-Line Rounded Pills + Crisp Vector Text
            // -----------------------------------------------------------------
            val isCentered = style.isCenteredLabel
            val extraRoomX = if (isCentered) dpF(10f) else 0f
            val layoutLeft = (bLeft - extraRoomX).coerceAtLeast(dpF(2f))
            val layoutRight = (bRight + extraRoomX).coerceAtMost(w - dpF(2f))
            val layoutWidth = max(14f, layoutRight - layoutLeft).toInt()
            val maxBlockHeight = max(10f, bBottom - bTop)

            val scaledOriginalLineH = style.avgOriginalLineHeight * scaleY
            val targetTextPx = (scaledOriginalLineH * 0.74f).coerceIn(spF(9f), spF(20f))
            val alignment = if (isCentered) Layout.Alignment.ALIGN_CENTER else Layout.Alignment.ALIGN_NORMAL

            val fitLayout = fitGoogleLensLayout(
                text = translatedText,
                layoutWidth = layoutWidth,
                maxHeight = maxBlockHeight,
                targetPx = targetTextPx,
                minPx = if (isCentered) minWordLabelPx else minParagraphPx,
                alignment = alignment,
                preventMidWordBreak = isCentered
            )

            val drawX = layoutLeft
            val drawY = (bTop + max(0f, (maxBlockHeight - fitLayout.height) / 2f))
                .coerceIn(0f, max(0f, h - fitLayout.height))

            // Draw snug rounded pill strictly behind each rendered non-blank line (zero border!)
            pillFillPaint.color = style.pillBgColor
            for (i in 0 until fitLayout.lineCount) {
                val lineStart = fitLayout.getLineStart(i)
                val lineEnd = fitLayout.getLineEnd(i)
                if (translatedText.substring(lineStart, lineEnd).isBlank()) continue

                val lineL = fitLayout.getLineLeft(i)
                val lineR = fitLayout.getLineRight(i)
                if (lineR <= lineL) continue

                val pLeft = (drawX + lineL - pillPadX).coerceAtLeast(0f)
                val pRight = (drawX + lineR + pillPadX).coerceAtMost(w)
                val pTop = (drawY + fitLayout.getLineTop(i) + pillPadY).coerceAtLeast(0f)
                val pBottom = (drawY + fitLayout.getLineBottom(i) - pillPadY).coerceAtMost(h)
                pillRect.set(pLeft, pTop, pRight, pBottom)
                canvas.drawRoundRect(pillRect, pillRadius, pillRadius, pillFillPaint)
            }

            textPaint.color = style.textColor
            textPaint.textSize = fitLayout.paint.textSize
            canvas.save()
            canvas.translate(drawX, drawY)
            fitLayout.draw(canvas)
            canvas.restore()

            drawSelectionHighlightIfNeeded(
                canvas, hitRect, inpaintRadius,
                isSingleSelected = selectedBlockId == block.id,
                multiIndex = selectedOrderMap[block.id]
            )
        }

        canvas.restore()

        if (isLoading) {
            loadingBorderPaint.alpha = (glowAlpha * 255).toInt().coerceIn(32, 230)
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
            val inset = dpF(1.5f)
            tempRect.set(inset, inset, w - inset, h - inset)
            canvas.drawRoundRect(tempRect, dpF(14f), dpF(14f), loadingBorderPaint)
        }
    }

    private val untouchedBrands = setOf("bkash", "youtube", "pinterest", "chrome")

    private fun shouldSkipVisualOverpaint(
        original: String,
        translated: String,
        targetLang: String
    ): Boolean {
        val o = original.trim()
        val t = translated.trim()
        if (t.isEmpty() || t.equals(o, ignoreCase = true)) return true
        // Never overpaint phone numbers or numeric IDs — keep original sharp digits visible & tappable
        if (ScreenTextExtractor.isPhoneOrNumericId(o)) return true
        // Never overpaint well-known app/brand names
        if (o.lowercase() in untouchedBrands) return true
        // Skip unchanged Latin brand/app names (e.g., "bKash", "YouTube", "Pinterest") in Bangla mode
        if (targetLang == LANG_BANGLA && isPureAsciiLatin(o) && !containsBangla(t)) {
            return true
        }
        return false
    }

    private fun isPureAsciiLatin(text: String): Boolean {
        var hasLatin = false
        for (ch in text) {
            if (ch.code > 127 && ch.isLetter()) return false
            if (ch in 'a'..'z' || ch in 'A'..'Z') hasLatin = true
        }
        return hasLatin
    }

    private fun containsBangla(text: String): Boolean =
        text.any { it.code in 0x0980..0x09FF }

    private fun fitGoogleLensLayout(
        text: String,
        layoutWidth: Int,
        maxHeight: Float,
        targetPx: Float,
        minPx: Float,
        alignment: Layout.Alignment,
        preventMidWordBreak: Boolean
    ): StaticLayout {
        val isSingleWord = preventMidWordBreak && !text.contains(' ')
        var size = max(minPx, targetPx)

        // First shrink until single words stay on 1 line (never "Pinteres\nt"!)
        if (isSingleWord) {
            while (size > minPx) {
                textPaint.textSize = size
                if (textPaint.measureText(text) <= layoutWidth) break
                size -= 0.7f
            }
            val layout = buildStaticLayout(text, layoutWidth, size, alignment)
            if (layout.lineCount == 1) return layout
            return buildStaticLayout(text, layoutWidth, minPx, alignment)
        }

        // For labels & paragraphs: start at matched original single-line height and scale down gently
        var layout = buildStaticLayout(text, layoutWidth, size, alignment)
        val allowedHeight = maxHeight + dpF(3f)
        while (layout.height > allowedHeight && size > minPx) {
            size = (size - 0.8f).coerceAtLeast(minPx)
            layout = buildStaticLayout(text, layoutWidth, size, alignment)
        }
        return layout
    }

    private fun buildStaticLayout(
        text: String,
        widthPx: Int,
        textSizePx: Float,
        alignment: Layout.Alignment
    ): StaticLayout {
        textPaint.textSize = textSizePx
        return StaticLayout.Builder.obtain(
            text,
            0,
            text.length,
            textPaint,
            widthPx.coerceAtLeast(10)
        )
            .setAlignment(alignment)
            .setIncludePad(false)
            .setLineSpacing(0f, 1.04f)
            .build()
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
            activeTapHighlightStroke.strokeWidth = dpF(1.5f) / max(1f, currentScale * 0.6f)
            canvas.drawRoundRect(boxRect, cornerRadius, cornerRadius, activeTapHighlightFill)
            canvas.drawRoundRect(boxRect, cornerRadius, cornerRadius, activeTapHighlightStroke)
        }
    }
}
