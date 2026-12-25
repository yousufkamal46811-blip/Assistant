package com.example

import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.speech.tts.TextToSpeech
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import android.util.TypedValue
import android.view.Gravity
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import java.util.Locale
import kotlin.math.max
import kotlin.math.min

class ScreenTranslateOverlayView(
    private val context: Context,
    private val screenshot: Bitmap,
    private val onDismissRequest: () -> Unit,
    private val onVoiceCommandRequest: () -> Unit
) {
    private val windowManager =
        context.getSystemService(Context.WINDOW_SERVICE) as WindowManager
    private val mainHandler = Handler(Looper.getMainLooper())
    private val density = context.resources.displayMetrics.density

    private var rootView: FrameLayout? = null
    private var canvasView: TranslationCanvasView? = null
    private var statusChip: TextView? = null
    private var toggleButton: TextView? = null
    private var detailCard: LinearLayout? = null
    private var detailOriginalText: TextView? = null
    private var detailBanglaText: TextView? = null

    private var blocks: List<TranslationBlock> = emptyList()
    private var selectedBlock: TranslationBlock? = null
    private var showOriginalMode = false
    private var isTranslating = true
    private var dismissed = false

    private var tts: TextToSpeech? = null
    private var ttsReady = false
    private var glowAnimator: ValueAnimator? = null

    private fun dp(value: Int): Int = (value * density).toInt()
    private fun dpF(value: Float): Float = value * density

    @SuppressLint("ClickableViewAccessibility")
    fun show() {
        if (rootView != null || dismissed) return

        val container = object : FrameLayout(context) {
            override fun dispatchKeyEvent(event: KeyEvent): Boolean {
                if (event.keyCode == KeyEvent.KEYCODE_BACK && event.action == KeyEvent.ACTION_UP) {
                    if (detailCard?.visibility == View.VISIBLE) {
                        hideDetailCard()
                    } else {
                        onDismissRequest()
                    }
                    return true
                }
                return super.dispatchKeyEvent(event)
            }
        }
        container.isFocusableInTouchMode = true
        container.requestFocus()
        container.setBackgroundColor(Color.BLACK)

        // 1. Frozen screenshot + glowing border + Lens-style translation boxes canvas
        val drawCanvas = TranslationCanvasView(context).apply {
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )
        }
        canvasView = drawCanvas
        container.addView(drawCanvas)

        // 2. Top status chip
        val topPadding = getStatusBarHeight() + dp(12)
        val chip = TextView(context).apply {
            text = "বাংলায় অনুবাদ করা হচ্ছে..."
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            setPadding(dp(18), dp(10), dp(18), dp(10))
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#E60F172A"))
                cornerRadius = dpF(24f)
                setStroke(dp(1), Color.parseColor("#CC00E5C0"))
            }
            elevation = dpF(8f)
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.WRAP_CONTENT,
                FrameLayout.LayoutParams.WRAP_CONTENT,
                Gravity.TOP or Gravity.CENTER_HORIZONTAL
            ).apply {
                topMargin = topPadding
            }
        }
        statusChip = chip
        container.addView(chip)

        // 3. Bottom area: Detail card (hidden initially) + Action bar
        val bottomWrapper = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            val navBarHeight = getNavigationBarHeight()
            setPadding(dp(12), dp(8), dp(12), navBarHeight + dp(12))
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.WRAP_CONTENT,
                Gravity.BOTTOM
            )
        }

        val card = buildDetailCard()
        card.visibility = View.GONE
        detailCard = card
        bottomWrapper.addView(card)

        val actionBar = buildActionBar()
        bottomWrapper.addView(actionBar)

        container.addView(bottomWrapper)

        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS or
                WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED,
            PixelFormat.TRANSLUCENT
        ).apply {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                layoutInDisplayCutoutMode =
                    WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            }
            gravity = Gravity.TOP or Gravity.START
        }

        rootView = container
        try {
            windowManager.addView(container, params)
            startGlowAnimation()
        } catch (_: Exception) {
            rootView = null
            onDismissRequest()
        }
    }

    private fun buildDetailCard(): LinearLayout {
        val card = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(14), dp(16), dp(14))
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#F5111A30"))
                cornerRadius = dpF(20f)
                setStroke(dp(1), Color.parseColor("#8000E5C0"))
            }
            elevation = dpF(12f)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                bottomMargin = dp(10)
            }
        }

        val headerRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }

        val title = TextView(context).apply {
            text = "অনুবাদ বিস্তারিত"
            setTextColor(Color.parseColor("#FF00E5C0"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        headerRow.addView(title)

        val closeIcon = ImageView(context).apply {
            setImageResource(R.drawable.ic_close)
            setColorFilter(Color.parseColor("#FFCBD5E1"))
            setPadding(dp(10), dp(10), dp(10), dp(10))
            minimumWidth = dp(48)
            minimumHeight = dp(48)
            contentDescription = "বন্ধ করুন"
            setOnClickListener { hideDetailCard() }
        }
        headerRow.addView(closeIcon)
        card.addView(headerRow)

        val scroll = ScrollView(context).apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
        }

        val contentColumn = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
        }

        val originalLabel = TextView(context).apply {
            text = "মূল লেখা:"
            setTextColor(Color.parseColor("#FF94A3B8"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
        }
        contentColumn.addView(originalLabel)

        val origView = TextView(context).apply {
            setTextColor(Color.parseColor("#FFE2E8F0"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            maxLines = 4
            setPadding(0, dp(2), 0, dp(8))
        }
        detailOriginalText = origView
        contentColumn.addView(origView)

        val bnLabel = TextView(context).apply {
            text = "বাংলা অনুবাদ:"
            setTextColor(Color.parseColor("#FF00E5C0"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
        }
        contentColumn.addView(bnLabel)

        val bnView = TextView(context).apply {
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 17f)
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            setPadding(0, dp(2), 0, dp(12))
        }
        detailBanglaText = bnView
        contentColumn.addView(bnView)

        scroll.addView(contentColumn)
        card.addView(scroll)

        val btnRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }

        val copyBtn = createCardActionButton(
            label = "কপি করুন",
            iconRes = R.drawable.ic_copy,
            bgColor = "#FF1E293B",
            strokeColor = "#FF4DA3FF"
        ) {
            selectedBlock?.let { block ->
                copyToClipboard(block.translatedText.ifBlank { block.originalText })
                Toast.makeText(context, "বাংলা লেখা কপি হয়েছে", Toast.LENGTH_SHORT).show()
            }
        }
        btnRow.addView(copyBtn)

        val spacer = View(context).apply {
            layoutParams = LinearLayout.LayoutParams(dp(10), 1)
        }
        btnRow.addView(spacer)

        val speakBtn = createCardActionButton(
            label = "বাংলায় শুনুন",
            iconRes = R.drawable.ic_speaker,
            bgColor = "#FF063B38",
            strokeColor = "#FF00E5C0"
        ) {
            selectedBlock?.let { block ->
                speakBangla(block.translatedText.ifBlank { block.originalText })
            }
        }
        btnRow.addView(speakBtn)

        card.addView(btnRow)
        return card
    }

    private fun createCardActionButton(
        label: String,
        iconRes: Int,
        bgColor: String,
        strokeColor: String,
        onClick: () -> Unit
    ): LinearLayout = LinearLayout(context).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER
        minimumHeight = dp(48)
        setPadding(dp(12), dp(10), dp(12), dp(10))
        background = GradientDrawable().apply {
            setColor(Color.parseColor(bgColor))
            cornerRadius = dpF(14f)
            setStroke(dp(1), Color.parseColor(strokeColor))
        }
        layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        setOnClickListener { onClick() }

        val icon = ImageView(context).apply {
            setImageResource(iconRes)
            setColorFilter(Color.WHITE)
            layoutParams = LinearLayout.LayoutParams(dp(18), dp(18)).apply {
                marginEnd = dp(6)
            }
        }
        val text = TextView(context).apply {
            text = label
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        }
        addView(icon)
        addView(text)
    }

    private fun buildActionBar(): LinearLayout {
        val bar = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(6), dp(6), dp(6), dp(6))
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#F00C1324"))
                cornerRadius = dpF(26f)
                setStroke(dp(1), Color.parseColor("#664DA3FF"))
            }
            elevation = dpF(12f)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
        }

        val toggle = createBarButton("মূল লেখা", "#FF1E293B") {
            showOriginalMode = !showOriginalMode
            toggleButton?.text = if (showOriginalMode) "বাংলা" else "মূল লেখা"
            canvasView?.invalidate()
        }
        toggleButton = toggle
        bar.addView(toggle)

        val copyAll = createBarButton("সব কপি", "#FF1E293B") {
            val allBangla = blocks
                .mapNotNull { it.translatedText.trim().takeIf(String::isNotEmpty) }
                .joinToString("\n")
            if (allBangla.isNotBlank()) {
                copyToClipboard(allBangla)
                Toast.makeText(context, "সব বাংলা অনুবাদ কপি হয়েছে", Toast.LENGTH_SHORT).show()
            } else {
                Toast.makeText(context, "কপি করার মতো লেখা নেই", Toast.LENGTH_SHORT).show()
            }
        }
        bar.addView(copyAll)

        val voiceBtn = createBarButton("ভয়েস", "#FF0C3A4F") {
            onVoiceCommandRequest()
        }
        bar.addView(voiceBtn)

        val closeBtn = createBarButton("✕ বন্ধ", "#FF4C1628") {
            onDismissRequest()
        }
        bar.addView(closeBtn)

        return bar
    }

    private fun createBarButton(
        label: String,
        bgColor: String,
        onClick: () -> Unit
    ): TextView = TextView(context).apply {
        text = label
        gravity = Gravity.CENTER
        setTextColor(Color.WHITE)
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
        typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        minimumHeight = dp(48)
        maxLines = 1
        setPadding(dp(8), dp(10), dp(8), dp(10))
        background = GradientDrawable().apply {
            setColor(Color.parseColor(bgColor))
            cornerRadius = dpF(20f)
        }
        layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            .apply {
                marginStart = dp(3)
                marginEnd = dp(3)
            }
        setOnClickListener { onClick() }
    }

    fun setStatus(message: String) {
        mainHandler.post {
            statusChip?.text = message
        }
    }

    fun showMessage(message: String) {
        mainHandler.post {
            isTranslating = false
            stopGlowAnimation()
            statusChip?.text = message
            canvasView?.invalidate()
        }
    }

    fun setTranslatedBlocks(translated: List<TranslationBlock>) {
        mainHandler.post {
            blocks = translated
            isTranslating = false
            stopGlowAnimation()
            statusChip?.text = "বাংলা অনুবাদ সম্পন্ন (${translated.size}টি) • যেকোনো লেখায় ট্যাপ করুন"
            canvasView?.invalidate()
        }
    }

    private fun showDetailForBlock(block: TranslationBlock) {
        selectedBlock = block
        detailOriginalText?.text = block.originalText
        detailBanglaText?.text = block.translatedText.ifBlank { block.originalText }
        detailCard?.visibility = View.VISIBLE
        canvasView?.invalidate()
    }

    private fun hideDetailCard() {
        selectedBlock = null
        detailCard?.visibility = View.GONE
        canvasView?.invalidate()
    }

    private fun copyToClipboard(text: String) {
        val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        clipboard.setPrimaryClip(ClipData.newPlainText("Bangla Quick Assist", text))
    }

    private fun speakBangla(text: String) {
        if (tts == null) {
            tts = TextToSpeech(context.applicationContext) { status ->
                if (status == TextToSpeech.SUCCESS) {
                    val bdLocale = Locale("bn", "BD")
                    val inLocale = Locale("bn", "IN")
                    val res = tts?.setLanguage(bdLocale)
                    if (res == TextToSpeech.LANG_MISSING_DATA ||
                        res == TextToSpeech.LANG_NOT_SUPPORTED
                    ) {
                        tts?.setLanguage(inLocale)
                    }
                    ttsReady = true
                    tts?.speak(text, TextToSpeech.QUEUE_FLUSH, null, "bqa_tts")
                } else {
                    mainHandler.post {
                        Toast.makeText(context, "TTS চালু করা যায়নি", Toast.LENGTH_SHORT).show()
                    }
                }
            }
        } else if (ttsReady) {
            tts?.speak(text, TextToSpeech.QUEUE_FLUSH, null, "bqa_tts")
        }
    }

    private fun startGlowAnimation() {
        glowAnimator?.cancel()
        glowAnimator = ValueAnimator.ofFloat(0.35f, 1f).apply {
            duration = 900L
            repeatMode = ValueAnimator.REVERSE
            repeatCount = ValueAnimator.INFINITE
            addUpdateListener {
                canvasView?.glowAlpha = it.animatedValue as Float
                canvasView?.invalidate()
            }
            start()
        }
    }

    private fun stopGlowAnimation() {
        glowAnimator?.cancel()
        glowAnimator = null
        canvasView?.glowAlpha = 0.25f
    }

    fun dismiss() {
        if (dismissed) return
        dismissed = true
        mainHandler.post {
            stopGlowAnimation()
            try {
                tts?.stop()
                tts?.shutdown()
            } catch (_: Exception) {
            }
            tts = null
            rootView?.let { view ->
                try {
                    windowManager.removeView(view)
                } catch (_: Exception) {
                }
            }
            rootView = null
            canvasView = null
            if (!screenshot.isRecycled) {
                screenshot.recycle()
            }
        }
    }

    private fun getStatusBarHeight(): Int {
        val resId = context.resources.getIdentifier("status_bar_height", "dimen", "android")
        return if (resId > 0) context.resources.getDimensionPixelSize(resId) else dp(28)
    }

    private fun getNavigationBarHeight(): Int {
        val resId = context.resources.getIdentifier("navigation_bar_height", "dimen", "android")
        return if (resId > 0) context.resources.getDimensionPixelSize(resId) else dp(24)
    }

    private inner class TranslationCanvasView(context: Context) : View(context) {
        var glowAlpha: Float = 0.8f

        private val bitmapPaint = Paint(Paint.FILTER_BITMAP_FLAG)
        private val dimPaint = Paint().apply { color = Color.parseColor("#38000000") }
        private val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = dpF(5f)
        }
        private val boxFillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
            color = Color.parseColor("#EB0C152B")
        }
        private val boxStrokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = dpF(1.2f)
            color = Color.parseColor("#9900E5C0")
        }
        private val selectedStrokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = dpF(2.5f)
            color = Color.parseColor("#FF00E5C0")
        }
        private val originalOutlinePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = dpF(1.5f)
            color = Color.parseColor("#CC4DA3FF")
        }
        private val textPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.NORMAL)
        }

        private val drawRectMap = mutableListOf<Pair<RectF, TranslationBlock>>()
        private val destRect = RectF()
        private val tempRect = RectF()

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            val w = width.toFloat()
            val h = height.toFloat()
            if (w <= 0f || h <= 0f || screenshot.isRecycled) return

            destRect.set(0f, 0f, w, h)
            canvas.drawBitmap(screenshot, null, destRect, bitmapPaint)

            if (isTranslating || !showOriginalMode) {
                canvas.drawRect(destRect, dimPaint)
            }

            // Glowing border while translating (subtle emerald frame once done)
            borderPaint.alpha = (glowAlpha * 255).toInt().coerceIn(40, 255)
            borderPaint.shader = LinearGradient(
                0f, 0f, w, h,
                intArrayOf(
                    Color.parseColor("#FF00E5C0"),
                    Color.parseColor("#FF4DA3FF"),
                    Color.parseColor("#FF00E5C0")
                ),
                null,
                Shader.TileMode.CLAMP
            )
            val inset = dpF(2.5f)
            tempRect.set(inset, inset, w - inset, h - inset)
            canvas.drawRoundRect(tempRect, dpF(20f), dpF(20f), borderPaint)

            // Draw Lens-style Bangla boxes mapped cleanly from screenshot pixels to canvas size
            drawRectMap.clear()
            val scaleX = w / max(1, screenshot.width).toFloat()
            val scaleY = h / max(1, screenshot.height).toFloat()
            val padX = dpF(4f)
            val padY = dpF(2f)

            for (block in blocks) {
                val rLeft = (block.bounds.left * scaleX - padX).coerceIn(0f, w - 8f)
                val rTop = (block.bounds.top * scaleY - padY).coerceIn(0f, h - 8f)
                val rRight = (block.bounds.right * scaleX + padX).coerceIn(rLeft + 24f, w)
                val rBottom = (block.bounds.bottom * scaleY + padY).coerceIn(rTop + 18f, h)
                val boxRect = RectF(rLeft, rTop, rRight, rBottom)
                drawRectMap.add(boxRect to block)

                val isSelected = selectedBlock?.id == block.id
                if (showOriginalMode) {
                    canvas.drawRoundRect(
                        boxRect,
                        dpF(6f),
                        dpF(6f),
                        if (isSelected) selectedStrokePaint else originalOutlinePaint
                    )
                    continue
                }

                val displayText = block.translatedText.ifBlank { block.originalText }
                val boxWidth = max(24f, boxRect.width() - dpF(6f))
                val boxHeight = max(16f, boxRect.height() - dpF(3f))

                // Auto-fit crisp Bangla text inside bounding rect
                var fontSizePx = min(max(boxHeight * 0.68f, dpF(9.5f)), dpF(19f))
                var layout: StaticLayout? = null
                while (fontSizePx >= dpF(8.5f)) {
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
                    if (candidate.height <= boxHeight + dpF(6f)) break
                    fontSizePx -= dpF(1f)
                }

                val finalLayout = layout ?: continue
                // Gently expand pill height only if translated Bangla needs extra room
                val renderedHeight = max(boxRect.height(), finalLayout.height + dpF(6f))
                val drawBox = RectF(
                    boxRect.left,
                    boxRect.top,
                    boxRect.right,
                    min(h - dpF(4f), boxRect.top + renderedHeight)
                )

                canvas.drawRoundRect(drawBox, dpF(7f), dpF(7f), boxFillPaint)
                canvas.drawRoundRect(
                    drawBox,
                    dpF(7f),
                    dpF(7f),
                    if (isSelected) selectedStrokePaint else boxStrokePaint
                )

                canvas.save()
                canvas.clipRect(drawBox)
                val textY = drawBox.top + max(dpF(2f), (drawBox.height() - finalLayout.height) / 2f)
                canvas.translate(drawBox.left + dpF(3f), textY)
                finalLayout.draw(canvas)
                canvas.restore()
            }
        }

        @SuppressLint("ClickableViewAccessibility")
        override fun onTouchEvent(event: MotionEvent): Boolean {
            if (event.action == MotionEvent.ACTION_UP) {
                val x = event.x
                val y = event.y
                val hit = drawRectMap.lastOrNull { (rect, _) -> rect.contains(x, y) }
                if (hit != null) {
                    showDetailForBlock(hit.second)
                    return true
                } else if (detailCard?.visibility == View.VISIBLE) {
                    hideDetailCard()
                    return true
                }
            }
            return true
        }
    }
}
