package com.example

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Typeface
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import android.util.TypedValue
import android.view.MotionEvent
import android.view.View
import java.text.BreakIterator
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min

/**
 * Crash-free custom partial text selector using StaticLayout + grapheme-safe BreakIterator
 * and two teardrop drag handles (NO EditText, NO system ActionMode).
 */
class PartialTextSelectorView(
    context: Context,
    private val onSelectionChanged: (String) -> Unit
) : View(context) {

    private val density = context.resources.displayMetrics.density
    private val scaledDensity = context.resources.displayMetrics.scaledDensity

    private fun dpF(value: Float): Float = value * density
    private fun spF(value: Float): Float = TypedValue.applyDimension(
        TypedValue.COMPLEX_UNIT_SP,
        value,
        resources.displayMetrics
    )

    private var textContent: String = ""
    private var graphemeBoundaries: IntArray = intArrayOf(0)
    private var textLayout: StaticLayout? = null
    private var textSizeSp: Float = 20f

    private var selStart: Int = 0
    private var selEnd: Int = 0

    private enum class DragHandle { NONE, START, END }
    private var activeDrag = DragHandle.NONE

    private val padHorizontal = dpF(16f)
    private val padTop = dpF(12f)
    private val padBottom = dpF(42f) // Room for bottom teardrop bulbs
    private val handleRadius = dpF(12f) // 24dp visual diameter bulb
    private val handleTouchRadius = dpF(26f) // 44dp+ easy touch hit zone

    private val textPaint = TextPaint(Paint.ANTI_ALIAS_FLAG or Paint.SUBPIXEL_TEXT_FLAG).apply {
        color = Color.WHITE
        typeface = Typeface.create(Typeface.DEFAULT, Typeface.NORMAL)
        textSize = spF(textSizeSp)
    }

    private val highlightPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#6600E5C0")
        style = Paint.Style.FILL
    }

    private val handlePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#FF00E5C0")
        style = Paint.Style.FILL
    }

    private val handleStrokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#FF070C18")
        style = Paint.Style.STROKE
        strokeWidth = dpF(1.6f)
    }

    private val cursorPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#FF00E5C0")
        strokeWidth = dpF(2f)
    }

    private val selectionPath = Path()
    private val handlePath = Path()

    fun setText(text: String, selectAllInitially: Boolean = true) {
        textContent = text
        graphemeBoundaries = computeGraphemeBoundaries(text)
        if (selectAllInitially && text.isNotEmpty()) {
            selStart = 0
            selEnd = text.length
        } else {
            selStart = 0
            selEnd = 0
        }
        rebuildLayout(width)
        requestLayout()
        invalidate()
        notifySelection()
    }

    fun setTextSizeSp(sizeSp: Float) {
        textSizeSp = sizeSp.coerceIn(18f, 32f)
        textPaint.textSize = spF(textSizeSp)
        rebuildLayout(width)
        requestLayout()
        invalidate()
    }

    fun selectAll() {
        selStart = 0
        selEnd = textContent.length
        invalidate()
        notifySelection()
    }

    fun selectRange(start: Int, end: Int) {
        if (textContent.isEmpty()) return
        val s = snapToGrapheme(start.coerceIn(0, textContent.length))
        val e = snapToGrapheme(end.coerceIn(0, textContent.length))
        selStart = min(s, e)
        selEnd = max(s, e)
        invalidate()
        notifySelection()
    }

    fun getSelectedText(): String {
        if (textContent.isEmpty() || selEnd <= selStart) return ""
        val s = selStart.coerceIn(0, textContent.length)
        val e = selEnd.coerceIn(s, textContent.length)
        return textContent.substring(s, e)
    }

    private fun notifySelection() {
        onSelectionChanged(getSelectedText())
    }

    private fun computeGraphemeBoundaries(text: String): IntArray {
        val iterator = BreakIterator.getCharacterInstance()
        iterator.setText(text)
        val list = ArrayList<Int>(text.length + 1)
        var boundary = iterator.first()
        while (boundary != BreakIterator.DONE) {
            list.add(boundary)
            boundary = iterator.next()
        }
        return if (list.isEmpty()) intArrayOf(0) else list.toIntArray()
    }

    private fun snapToGrapheme(offset: Int): Int {
        if (graphemeBoundaries.isEmpty()) return 0
        var best = graphemeBoundaries[0]
        var bestDist = abs(offset - best)
        for (b in graphemeBoundaries) {
            val d = abs(offset - b)
            if (d < bestDist) {
                bestDist = d
                best = b
            }
        }
        return best
    }

    private fun rebuildLayout(availableWidth: Int) {
        if (textContent.isEmpty()) {
            textLayout = null
            return
        }
        val contentWidth = max(dpF(80f).toInt(), availableWidth - (padHorizontal * 2).toInt())
        textLayout = StaticLayout.Builder.obtain(
            textContent,
            0,
            textContent.length,
            textPaint,
            contentWidth
        )
            .setAlignment(Layout.Alignment.ALIGN_NORMAL)
            .setLineSpacing(0f, 1.35f)
            .setIncludePad(true)
            .build()
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val widthSize = MeasureSpec.getSize(widthMeasureSpec).coerceAtLeast(dpF(160f).toInt())
        rebuildLayout(widthSize)
        val layoutHeight = textLayout?.height ?: (spF(textSizeSp) * 2f).toInt()
        val desiredHeight = (layoutHeight + padTop + padBottom).toInt()
        setMeasuredDimension(widthSize, desiredHeight)
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val layout = textLayout ?: return

        canvas.save()
        canvas.translate(padHorizontal, padTop)

        if (selEnd > selStart) {
            selectionPath.reset()
            layout.getSelectionPath(selStart, selEnd, selectionPath)
            canvas.drawPath(selectionPath, highlightPaint)
        }

        layout.draw(canvas)

        // Draw crisp anchor bars & teardrop drag handles at selStart and selEnd
        if (textContent.isNotEmpty()) {
            val startPos = getCharAnchor(layout, selStart)
            val endPos = getCharAnchor(layout, selEnd)

            // Vertical selection edge bars
            canvas.drawLine(startPos.x, startPos.top, startPos.x, startPos.bottom, cursorPaint)
            canvas.drawLine(endPos.x, endPos.top, endPos.x, endPos.bottom, cursorPaint)

            // Start teardrop (bulb shifted slightly left of start anchor)
            drawTeardropHandle(canvas, startPos.x, startPos.bottom, isStart = true)
            // End teardrop (bulb shifted slightly right of end anchor)
            drawTeardropHandle(canvas, endPos.x, endPos.bottom, isStart = false)
        }

        canvas.restore()
    }

    private fun drawTeardropHandle(canvas: Canvas, anchorX: Float, anchorY: Float, isStart: Boolean) {
        val r = handleRadius
        val cx = if (isStart) anchorX - r * 0.65f else anchorX + r * 0.65f
        val cy = anchorY + r * 1.15f

        handlePath.reset()
        handlePath.addCircle(cx, cy, r, Path.Direction.CW)
        // Small pointer connecting bulb cleanly to the selection edge
        handlePath.moveTo(anchorX, anchorY)
        handlePath.lineTo(cx + if (isStart) r * 0.7f else -r * 0.7f, cy - r * 0.45f)
        handlePath.lineTo(cx + if (isStart) -r * 0.15f else r * 0.15f, cy - r * 0.8f)
        handlePath.close()

        canvas.drawPath(handlePath, handlePaint)
        canvas.drawCircle(cx, cy, r, handleStrokePaint)
    }

    private data class AnchorPoint(val x: Float, val top: Float, val bottom: Float)

    private fun getCharAnchor(layout: StaticLayout, offset: Int): AnchorPoint {
        val safe = offset.coerceIn(0, textContent.length)
        val line = layout.getLineForOffset(safe)
        val x = layout.getPrimaryHorizontal(safe)
        val top = layout.getLineTop(line).toFloat()
        val bottom = layout.getLineBottom(line).toFloat()
        return AnchorPoint(x, top, bottom)
    }

    private fun getHandleCenter(layout: StaticLayout, offset: Int, isStart: Boolean): Pair<Float, Float> {
        val anchor = getCharAnchor(layout, offset)
        val r = handleRadius
        val cx = (if (isStart) anchor.x - r * 0.65f else anchor.x + r * 0.65f) + padHorizontal
        val cy = anchor.bottom + r * 1.15f + padTop
        return cx to cy
    }

    private fun findOffsetForTouch(layout: StaticLayout, x: Float, y: Float): Int {
        val localY = (y - padTop).coerceIn(0f, layout.height.toFloat()).toInt()
        val localX = (x - padHorizontal).coerceIn(0f, layout.width.toFloat())
        val line = layout.getLineForVertical(localY)
        val rawOffset = layout.getOffsetForHorizontal(line, localX)
        return snapToGrapheme(rawOffset)
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean {
        val layout = textLayout ?: return false
        if (textContent.isEmpty()) return false

        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                val (sx, sy) = getHandleCenter(layout, selStart, isStart = true)
                val (ex, ey) = getHandleCenter(layout, selEnd, isStart = false)
                val distStart = hypot(event.x - sx, event.y - sy)
                val distEnd = hypot(event.x - ex, event.y - ey)

                activeDrag = when {
                    distStart <= handleTouchRadius && distStart <= distEnd -> DragHandle.START
                    distEnd <= handleTouchRadius -> DragHandle.END
                    else -> DragHandle.NONE
                }

                if (activeDrag != DragHandle.NONE) {
                    parent?.requestDisallowInterceptTouchEvent(true)
                }
                return true
            }
            MotionEvent.ACTION_MOVE -> {
                if (activeDrag == DragHandle.NONE) return true
                parent?.requestDisallowInterceptTouchEvent(true)
                // Offset touch slightly upward so the user sees the text above their finger
                val target = findOffsetForTouch(layout, event.x, event.y - handleRadius * 1.4f)
                if (activeDrag == DragHandle.START) {
                    if (target > selEnd) {
                        selStart = selEnd
                        selEnd = target
                        activeDrag = DragHandle.END
                    } else {
                        selStart = target
                    }
                } else {
                    if (target < selStart) {
                        selEnd = selStart
                        selStart = target
                        activeDrag = DragHandle.START
                    } else {
                        selEnd = target
                    }
                }
                invalidate()
                notifySelection()
                return true
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                if (activeDrag == DragHandle.NONE && event.actionMasked == MotionEvent.ACTION_UP) {
                    // Single tap on text selects that exact word cleanly
                    val tapOffset = findOffsetForTouch(layout, event.x, event.y)
                    selectWordAt(tapOffset)
                }
                activeDrag = DragHandle.NONE
                parent?.requestDisallowInterceptTouchEvent(false)
                return true
            }
        }
        return super.onTouchEvent(event)
    }

    private fun selectWordAt(offset: Int) {
        if (textContent.isEmpty()) return
        val wordIterator = BreakIterator.getWordInstance()
        wordIterator.setText(textContent)
        val safe = offset.coerceIn(0, textContent.length)
        var start = wordIterator.preceding(safe.coerceAtMost(textContent.length - 1) + 1)
        if (start == BreakIterator.DONE) start = 0
        var end = wordIterator.following(start)
        if (end == BreakIterator.DONE) end = textContent.length
        while (start < end && textContent[start].isWhitespace()) start++
        while (end > start && textContent[end - 1].isWhitespace()) end--
        if (end > start) {
            selectRange(start, end)
        }
    }
}
