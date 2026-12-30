package com.example

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.text.Editable
import android.text.InputType
import android.text.TextUtils
import android.text.TextWatcher
import android.util.TypedValue
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.WindowManager
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.roundToInt

class ScreenTranslateOverlayView(
    private val context: Context,
    private val screenshot: Bitmap,
    initialTargetLang: String,
    private val statusBarCutoffY: Int,
    private val navBarCutoffY: Int,
    private val onDismissRequest: () -> Unit
) {
    private val windowManager =
        context.getSystemService(Context.WINDOW_SERVICE) as WindowManager
    private val mainHandler = Handler(Looper.getMainLooper())
    private val uiScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val density = context.resources.displayMetrics.density

    private fun dp(value: Int): Int = (value * density).toInt()
    private fun dpF(value: Float): Float = value * density

    private var rootView: FrameLayout? = null
    private var zoomCanvas: ZoomableTranslateCanvasView? = null
    private var statusBadge: TextView? = null
    private var zoomLensBannerBtn: TextView? = null
    private var zoomLabelView: TextView? = null
    private var multiToggleBtn: TextView? = null
    private var multiConfirmChip: TextView? = null
    private var bottomDockView: LinearLayout? = null

    private var langTabBn: TextView? = null
    private var langTabEn: TextView? = null
    private var langTabOrig: TextView? = null

    // Partial Copy Bottom Sheet
    private var sheetBackdrop: FrameLayout? = null
    private var sheetTabBn: TextView? = null
    private var sheetTabEn: TextView? = null
    private var sheetTabOrig: TextView? = null
    private var sheetStatusLine: TextView? = null
    private var selectorScrollView: ScrollView? = null
    private var selectorView: PartialTextSelectorView? = null
    private var inlineEditView: EditText? = null
    private var editToggleBtn: TextView? = null
    private var wordChipsScroll: HorizontalScrollView? = null
    private var wordChipsRow: LinearLayout? = null
    private var sheetCopySelectedBtn: TextView? = null

    private var blocks: List<DetectedTextBlock> = emptyList()
    private var currentDisplayMode: String = initialTargetLang
    private var languageSwitchJob: Job? = null
    private var superScanJob: Job? = null
    private var isSuperScanning: Boolean = false
    private var lastSharpenedCrop: Bitmap? = null

    private var popupBlocks: List<DetectedTextBlock> = emptyList()
    private var popupMode: String = initialTargetLang
    private var popupFontSp: Float = 20f
    private var popupJob: Job? = null
    private var currentPopupText: String = ""
    private var currentSelectedSubstring: String = ""
    private var isInlineEditMode: Boolean = false
    private var chromeVisible = true
    private var dismissed = false

    fun show() {
        if (rootView != null || dismissed) return

        val container = object : FrameLayout(context) {
            override fun dispatchKeyEvent(event: KeyEvent): Boolean {
                if (event.keyCode == KeyEvent.KEYCODE_BACK && event.action == KeyEvent.ACTION_UP) {
                    when {
                        isInlineEditMode -> setInlineEditMode(false)
                        sheetBackdrop?.visibility == View.VISIBLE -> closePartialSheet()
                        zoomCanvas?.isMultiSelectMode() == true -> toggleMultiSelectMode(false)
                        !chromeVisible -> setChromeVisible(true)
                        else -> onDismissRequest()
                    }
                    return true
                }
                return super.dispatchKeyEvent(event)
            }
        }
        container.isFocusableInTouchMode = true
        container.requestFocus()
        container.setBackgroundColor(Color.BLACK)

        // 1. Google-Lens Two-Pass 5x Zoomable Canvas
        val canvas = ZoomableTranslateCanvasView(
            context = context,
            screenshot = screenshot,
            onSingleBlockTap = { block -> openPartialSheet(listOf(block)) },
            onEmptySpaceTap = { setChromeVisible(!chromeVisible) },
            onMultiSelectionChanged = { count -> updateMultiConfirmChip(count) },
            onZoomChanged = { scale -> updateZoomLabel(scale) }
        ).apply {
            setDisplayMode(currentDisplayMode)
            startGlow()
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )
        }
        zoomCanvas = canvas
        container.addView(canvas)

        // 2. Compact Bottom Dock ONLY
        val bottomDock = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            val navH = getNavigationBarHeight()
            setPadding(dp(8), dp(4), dp(8), navH + dp(8))
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.WRAP_CONTENT,
                Gravity.BOTTOM
            )
        }
        bottomDockView = bottomDock

        // Transient status pill
        val badge = TextView(context).apply {
            text = if (currentDisplayMode == LANG_ENGLISH) "Scanning screen..." else "স্ক্রিন স্ক্যান করা হচ্ছে..."
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f)
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            setPadding(dp(12), dp(5), dp(12), dp(5))
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#E00B1326"))
                cornerRadius = dpF(14f)
            }
            elevation = dpF(6f)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                bottomMargin = dp(6)
            }
        }
        statusBadge = badge
        bottomDock.addView(badge)

        // 1-tap button offered after zoomed super-scan: "জুম করা অংশটি Google Lens-এ খুলুন"
        val zoomedLensBtn = TextView(context).apply {
            visibility = View.GONE
            text = "🔍 জুম করা অংশটি Google Lens-এ খুলুন"
            setTextColor(Color.parseColor("#FF070C18"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            gravity = Gravity.CENTER
            minimumHeight = dp(38)
            setPadding(dp(14), dp(7), dp(14), dp(7))
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#FF4DA3FF"))
                cornerRadius = dpF(19f)
                setStroke(dp(1), Color.parseColor("#88FFFFFF"))
            }
            elevation = dpF(10f)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                bottomMargin = dp(6)
            }
            setOnClickListener {
                val crop = lastSharpenedCrop
                if (crop != null && !crop.isRecycled) {
                    uiScope.launch {
                        GoogleLensBridge.openInGoogleLensAsync(context, crop)
                    }
                } else {
                    sendCurrentViewToGoogleLens()
                }
            }
        }
        zoomLensBannerBtn = zoomedLensBtn
        bottomDock.addView(zoomedLensBtn)

        val confirmChip = TextView(context).apply {
            visibility = View.GONE
            text = "অংশ বেছে নিন"
            setTextColor(Color.parseColor("#FF070C18"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            gravity = Gravity.CENTER
            minimumHeight = dp(40)
            setPadding(dp(18), dp(8), dp(18), dp(8))
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#FFF59E0B"))
                cornerRadius = dpF(20f)
            }
            elevation = dpF(10f)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                bottomMargin = dp(6)
            }
            setOnClickListener {
                val selected = zoomCanvas?.getSelectedMultiBlocks().orEmpty()
                if (selected.isNotEmpty()) {
                    openPartialSheet(selected)
                }
            }
        }
        multiConfirmChip = confirmChip
        bottomDock.addView(confirmChip)

        // Compact floating pill: [ বাংলা | English | মূল | Lens ]
        bottomDock.addView(buildCompactLanguagePill())

        // Compact bottom toolbar: [ − ] [ ১০০% ] [ + ] | [🔍 ঘোলা স্ক্যান] | [✂️ বহু-লাইন] | [সব কপি] | [✕]
        bottomDock.addView(buildCompactBottomBar())

        container.addView(bottomDock)

        // 3. Infinix-Style Partial Copy Bottom Sheet with inline [✏️ ঠিক করুন] EditText toggle
        val sheetOverlay = buildPartialCopySheet()
        sheetOverlay.visibility = View.GONE
        sheetBackdrop = sheetOverlay
        container.addView(sheetOverlay)

        @Suppress("DEPRECATION")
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
            softInputMode = WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE
            gravity = Gravity.TOP or Gravity.START
        }

        rootView = container
        try {
            windowManager.addView(container, params)
            updateLangTabStyles()
            updateZoomLabel(1.0f)
        } catch (_: Exception) {
            rootView = null
            onDismissRequest()
        }
    }

    private fun buildCompactLanguagePill(): LinearLayout {
        val pill = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(3), dp(2), dp(3), dp(2))
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#E00B1326"))
                cornerRadius = dpF(18f)
                setStroke(dp(1), Color.parseColor("#33FFFFFF"))
            }
            elevation = dpF(10f)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                dp(36)
            ).apply {
                bottomMargin = dp(6)
            }
        }

        val tabBn = createPillTab("বাংলা") { switchScreenLanguage(LANG_BANGLA) }
        val tabEn = createPillTab("English") { switchScreenLanguage(LANG_ENGLISH) }
        val tabOrig = createPillTab("মূল") { switchScreenLanguage(LANG_ORIGINAL) }

        val sep = View(context).apply {
            setBackgroundColor(Color.parseColor("#44FFFFFF"))
            layoutParams = LinearLayout.LayoutParams(dp(1), dp(18)).apply {
                marginStart = dp(2)
                marginEnd = dp(2)
            }
        }

        val lensTab = createPillTab("Lens") { sendCurrentViewToGoogleLens() }.apply {
            setTextColor(Color.parseColor("#FF7CC4FF"))
        }

        langTabBn = tabBn
        langTabEn = tabEn
        langTabOrig = tabOrig

        pill.addView(tabBn)
        pill.addView(tabEn)
        pill.addView(tabOrig)
        pill.addView(sep)
        pill.addView(lensTab)
        return pill
    }

    private fun createPillTab(label: String, onClick: () -> Unit): TextView = TextView(context).apply {
        text = label
        gravity = Gravity.CENTER
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
        typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        setPadding(dp(13), dp(4), dp(13), dp(4))
        layoutParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.WRAP_CONTENT,
            LinearLayout.LayoutParams.MATCH_PARENT
        )
        setOnClickListener { onClick() }
    }

    private fun updateLangTabStyles() {
        applySegmentStyle(langTabBn, currentDisplayMode == LANG_BANGLA, "#FF00E5C0", "#FF070C18")
        applySegmentStyle(langTabEn, currentDisplayMode == LANG_ENGLISH, "#FF4DA3FF", "#FF070C18")
        applySegmentStyle(langTabOrig, currentDisplayMode == LANG_ORIGINAL, "#FFCBD5E1", "#FF070C18")
    }

    private fun applySegmentStyle(
        tab: TextView?,
        selected: Boolean,
        activeBgHex: String,
        activeTextHex: String
    ) {
        tab ?: return
        tab.setTextColor(
            if (selected) Color.parseColor(activeTextHex) else Color.parseColor("#FFE2E8F0")
        )
        tab.background = if (selected) {
            GradientDrawable().apply {
                setColor(Color.parseColor(activeBgHex))
                cornerRadius = dpF(15f)
            }
        } else {
            null
        }
    }

    private fun buildCompactBottomBar(): FrameLayout {
        val wrapper = FrameLayout(context).apply {
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#E00B1326"))
                cornerRadius = dpF(22f)
                setStroke(dp(1), Color.parseColor("#33FFFFFF"))
            }
            elevation = dpF(10f)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
        }

        val hScroll = HorizontalScrollView(context).apply {
            isHorizontalScrollBarEnabled = false
            isFillViewport = true
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.WRAP_CONTENT
            )
        }

        val bar = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(3), dp(3), dp(3), dp(3))
        }

        val zoomOut = createCompactBarBtn("−", "#FF1A2540", padH = 9) {
            zoomCanvas?.zoomOut()
        }
        val zoomTxt = createCompactBarBtn("১০০%", "#FF111B33", padH = 8) {
            zoomCanvas?.resetZoom()
        }
        zoomLabelView = zoomTxt
        val zoomIn = createCompactBarBtn("+", "#FF1A2540", padH = 9) {
            zoomCanvas?.zoomIn()
        }

        val divider = View(context).apply {
            setBackgroundColor(Color.parseColor("#33FFFFFF"))
            layoutParams = LinearLayout.LayoutParams(dp(1), dp(22)).apply {
                marginStart = dp(2)
                marginEnd = dp(2)
            }
        }

        val superScanBtn = createCompactBarBtn("🔍 ঘোলা স্ক্যান", "#FF18365C", padH = 9) {
            runZoomedSuperScan()
        }.apply {
            setTextColor(Color.parseColor("#FF7CC4FF"))
        }

        val multiBtn = createCompactBarBtn("✂️ বহু-লাইন", "#FF1A2540", padH = 8) {
            val next = !(zoomCanvas?.isMultiSelectMode() ?: false)
            toggleMultiSelectMode(next)
        }
        multiToggleBtn = multiBtn

        val copyAllBtn = createCompactBarBtn("সব কপি", "#FF0A3B38", padH = 9) {
            val mode = currentDisplayMode
            val joined = blocks.joinToString("\n") { it.textFor(mode) }.trim()
            if (joined.isNotBlank()) {
                copyToClipboard(joined)
                val msg = when (mode) {
                    LANG_ENGLISH -> "All English text copied"
                    LANG_ORIGINAL -> "All original text copied"
                    else -> "সব বাংলা অনুবাদ কপি হয়েছে"
                }
                Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
            }
        }

        val closeBtn = createCompactBarBtn("✕", "#FF4C1628", padH = 10) {
            onDismissRequest()
        }

        bar.addView(zoomOut)
        bar.addView(zoomTxt)
        bar.addView(zoomIn)
        bar.addView(divider)
        bar.addView(superScanBtn)
        bar.addView(multiBtn)
        bar.addView(copyAllBtn)
        bar.addView(closeBtn)

        hScroll.addView(bar)
        wrapper.addView(hScroll)
        return wrapper
    }

    private fun createCompactBarBtn(
        label: String,
        bgHex: String,
        padH: Int,
        onClick: () -> Unit
    ): TextView = TextView(context).apply {
        text = label
        gravity = Gravity.CENTER
        setTextColor(Color.WHITE)
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.2f)
        typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        minimumHeight = dp(40)
        maxLines = 1
        ellipsize = TextUtils.TruncateAt.END
        setPadding(dp(padH), dp(6), dp(padH), dp(6))
        background = GradientDrawable().apply {
            setColor(Color.parseColor(bgHex))
            cornerRadius = dpF(17f)
        }
        layoutParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.WRAP_CONTENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply {
            marginStart = dp(2)
            marginEnd = dp(2)
        }
        setOnClickListener { onClick() }
    }

    private fun sendCurrentViewToGoogleLens() {
        val canvas = zoomCanvas
        val scale = canvas?.getCurrentScale() ?: 1.0f
        if (screenshot.isRecycled) return

        uiScope.launch {
            if (scale > 1.3f && canvas != null) {
                showStatusMessage("জুম করা অংশ Lens-এ পাঠানো হচ্ছে...")
                val visibleRect = canvas.getVisibleScreenshotRect()
                val crop = withContext(Dispatchers.Default) {
                    ImageEnhanceHelper.createSharpenedZoomCrop(screenshot, visibleRect)
                }
                if (crop != null) {
                    try {
                        GoogleLensBridge.openInGoogleLensAsync(context, crop)
                    } finally {
                        if (!crop.isRecycled) crop.recycle()
                    }
                } else {
                    GoogleLensBridge.openInGoogleLensAsync(context, screenshot)
                }
            } else {
                showStatusMessage("Google Lens-এ পাঠানো হচ্ছে...")
                GoogleLensBridge.openInGoogleLensAsync(context, screenshot)
            }
            mainHandler.postDelayed({
                if (!dismissed) statusBadge?.visibility = View.GONE
            }, 900L)
        }
    }

    private fun runZoomedSuperScan() {
        if (isSuperScanning) return
        val canvas = zoomCanvas ?: return
        if (screenshot.isRecycled) return

        isSuperScanning = true
        superScanJob?.cancel()
        val cropRect: Rect = canvas.getVisibleScreenshotRect()
        canvas.startGlow()
        showStatusMessage("২× ঘোলা লেখা ও নাম্বার স্ক্যান হচ্ছে...")

        superScanJob = uiScope.launch {
            try {
                val (sharpenedCrop, recovered) = ScreenTranslateController.superScanZoomedRegion(
                    sourceScreenshot = screenshot,
                    cropRectInBitmap = cropRect,
                    existingBlocks = blocks,
                    statusBarCutoffY = statusBarCutoffY,
                    navBarCutoffY = navBarCutoffY,
                    density = density,
                    targetLang = currentDisplayMode
                )

                // Replace and recycle previous sharpened crop bitmap
                val prev = lastSharpenedCrop
                lastSharpenedCrop = sharpenedCrop
                if (prev != null && prev !== sharpenedCrop && !prev.isRecycled) {
                    prev.recycle()
                }
                zoomLensBannerBtn?.visibility =
                    if (sharpenedCrop != null && !sharpenedCrop.isRecycled) View.VISIBLE else View.GONE

                if (recovered.isNotEmpty()) {
                    val merged = blocks + recovered
                    blocks = merged
                    canvas.setBlocks(merged)
                    val cnt = if (currentDisplayMode == LANG_ENGLISH) {
                        "${recovered.size}"
                    } else {
                        toBanglaDigits(recovered.size.toString())
                    }
                    showStatusMessage("নতুন $cnt টি লেখা/নাম্বার পাওয়া গেছে", autoHideMs = 2600L)
                } else {
                    showStatusMessage("কোনো নতুন লেখা নেই — Google Lens-এ খুলে দেখুন", autoHideMs = 2600L)
                }
            } catch (_: Exception) {
                showStatusMessage("ঘোলা স্ক্যানে সমস্যা হয়েছে", autoHideMs = 1800L)
            } finally {
                isSuperScanning = false
                canvas.stopGlow()
            }
        }
    }

    private fun toggleMultiSelectMode(enabled: Boolean) {
        zoomCanvas?.setMultiSelectMode(enabled)
        multiToggleBtn?.background = GradientDrawable().apply {
            setColor(Color.parseColor(if (enabled) "#FFF59E0B" else "#FF1A2540"))
            cornerRadius = dpF(17f)
        }
        multiToggleBtn?.setTextColor(
            if (enabled) Color.parseColor("#FF070C18") else Color.WHITE
        )
        if (!enabled) {
            multiConfirmChip?.visibility = View.GONE
        } else {
            showStatusMessage("কপি করতে ২ বা ততোধিক লাইনে ট্যাপ করুন", autoHideMs = 2400L)
        }
    }

    private fun updateMultiConfirmChip(count: Int) {
        val chip = multiConfirmChip ?: return
        if (count > 0 && zoomCanvas?.isMultiSelectMode() == true) {
            val countStr =
                if (currentDisplayMode == LANG_ENGLISH) "$count" else toBanglaDigits(count.toString())
            chip.text = if (currentDisplayMode == LANG_ENGLISH) {
                "Select Phrase ($countStr)"
            } else {
                "অংশ বেছে নিন ($countStr টি)"
            }
            chip.visibility = View.VISIBLE
        } else {
            chip.visibility = View.GONE
        }
    }

    private fun setChromeVisible(visible: Boolean) {
        chromeVisible = visible
        val dock = bottomDockView ?: return
        if (visible) {
            dock.visibility = View.VISIBLE
            dock.animate().alpha(1f).translationY(0f).setDuration(180L).start()
        } else {
            dock.animate().alpha(0f).translationY(dpF(24f)).setDuration(180L)
                .withEndAction { if (!chromeVisible) dock.visibility = View.GONE }.start()
        }
    }

    private fun updateZoomLabel(scale: Float) {
        val percent = (scale * 100f).roundToInt().coerceIn(100, 500)
        zoomLabelView?.text = if (currentDisplayMode == LANG_ENGLISH) {
            "$percent%"
        } else {
            "${toBanglaDigits(percent.toString())}%"
        }
    }

    fun setDetectedBlocks(newBlocks: List<DetectedTextBlock>) {
        mainHandler.post {
            blocks = newBlocks
            zoomCanvas?.setBlocks(newBlocks)
        }
    }

    fun onLanguageTranslationFinished(lang: String) {
        mainHandler.post {
            zoomCanvas?.stopGlow()
            if (currentDisplayMode == lang) {
                zoomCanvas?.setDisplayMode(lang)
                val msg = when (lang) {
                    LANG_ENGLISH -> "English ready"
                    else -> "বাংলা অনুবাদ প্রস্তুত"
                }
                showStatusMessage(msg, autoHideMs = 1500L)
            }
        }
    }

    fun showStatusMessage(message: String, autoHideMs: Long = 0L) {
        mainHandler.post {
            val badge = statusBadge ?: return@post
            badge.text = message
            badge.visibility = View.VISIBLE
            badge.alpha = 1f
            if (autoHideMs > 0L) {
                mainHandler.postDelayed({
                    if (!dismissed && badge.text == message) {
                        badge.animate().alpha(0f).setDuration(240L).withEndAction {
                            badge.visibility = View.GONE
                        }.start()
                    }
                }, autoHideMs)
            }
        }
    }

    private fun switchScreenLanguage(targetLang: String) {
        if (currentDisplayMode == targetLang && !GoogleTranslateClient.needsNetworkForAny(blocks, targetLang)) {
            return
        }
        languageSwitchJob?.cancel()
        currentDisplayMode = targetLang
        updateLangTabStyles()
        updateZoomLabel(zoomCanvas?.getCurrentScale() ?: 1.0f)

        if (targetLang == LANG_ORIGINAL) {
            zoomCanvas?.stopGlow()
            zoomCanvas?.setDisplayMode(LANG_ORIGINAL)
            showStatusMessage("মূল স্ক্রিন", autoHideMs = 1000L)
            return
        }

        if (blocks.isEmpty()) {
            zoomCanvas?.setDisplayMode(targetLang)
            return
        }

        if (!GoogleTranslateClient.needsNetworkForAny(blocks, targetLang)) {
            zoomCanvas?.stopGlow()
            zoomCanvas?.setDisplayMode(targetLang)
            return
        }

        zoomCanvas?.startGlow()
        showStatusMessage(
            if (targetLang == LANG_ENGLISH) "Translating to English..."
            else "বাংলায় অনুবাদ করা হচ্ছে..."
        )

        languageSwitchJob = uiScope.launch {
            GoogleTranslateClient.translateBlocks(blocks, targetLang)
            onLanguageTranslationFinished(targetLang)
        }
    }

    // =========================================================================
    // INFINIX-STYLE PARTIAL COPY BOTTOM SHEET + INLINE EDIT TOGGLE
    // =========================================================================

    private fun buildPartialCopySheet(): FrameLayout {
        val backdrop = FrameLayout(context).apply {
            setBackgroundColor(Color.parseColor("#88000000"))
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )
            setOnClickListener { closePartialSheet() }
        }

        val sheet = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            val navH = getNavigationBarHeight()
            setPadding(dp(14), dp(12), dp(14), navH + dp(12))
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#FA0E162B"))
                cornerRadii = floatArrayOf(
                    dpF(24f), dpF(24f), dpF(24f), dpF(24f),
                    0f, 0f, 0f, 0f
                )
                setStroke(dp(1), Color.parseColor("#8800E5C0"))
            }
            elevation = dpF(20f)
            isClickable = true
            isFocusable = true
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.WRAP_CONTENT,
                Gravity.BOTTOM
            )
        }

        val grab = View(context).apply {
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#5594A3B8"))
                cornerRadius = dpF(3f)
            }
            layoutParams = LinearLayout.LayoutParams(dp(42), dp(4)).apply {
                gravity = Gravity.CENTER_HORIZONTAL
                bottomMargin = dp(10)
            }
        }
        sheet.addView(grab)

        // Row 1: Language tabs [বাংলা | English | মূল লেখা]
        val tabGroup = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#FF070C18"))
                cornerRadius = dpF(16f)
            }
            setPadding(dp(3), dp(3), dp(3), dp(3))
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                bottomMargin = dp(6)
            }
        }
        val stBn = createSheetTab("বাংলা") { switchPopupLanguage(LANG_BANGLA) }
        val stEn = createSheetTab("English") { switchPopupLanguage(LANG_ENGLISH) }
        val stOrig = createSheetTab("মূল লেখা") { switchPopupLanguage(LANG_ORIGINAL) }
        sheetTabBn = stBn
        sheetTabEn = stEn
        sheetTabOrig = stOrig
        tabGroup.addView(stBn)
        tabGroup.addView(stEn)
        tabGroup.addView(stOrig)
        sheet.addView(tabGroup)

        // Row 2: Tools [✏️ ঠিক করুন] [A−] [A+] [সবটুকু]
        val toolsRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                bottomMargin = dp(4)
            }
        }
        val editBtn = createSmallSheetTool("✏️ ঠিক করুন") {
            setInlineEditMode(!isInlineEditMode)
        }.apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                marginEnd = dp(4)
            }
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#FF1C3554"))
                cornerRadius = dpF(12f)
                setStroke(dp(1), Color.parseColor("#554DA3FF"))
            }
            setTextColor(Color.parseColor("#FF93C5FD"))
        }
        editToggleBtn = editBtn
        toolsRow.addView(editBtn)

        val spacer = View(context).apply {
            layoutParams = LinearLayout.LayoutParams(0, 1, 1f)
        }
        toolsRow.addView(spacer)

        val fontMinus = createSmallSheetTool("A−") {
            popupFontSp = (popupFontSp - 2f).coerceAtLeast(18f)
            selectorView?.setTextSizeSp(popupFontSp)
            inlineEditView?.setTextSize(TypedValue.COMPLEX_UNIT_SP, popupFontSp)
        }
        val fontPlus = createSmallSheetTool("A+") {
            popupFontSp = (popupFontSp + 2f).coerceAtMost(32f)
            selectorView?.setTextSizeSp(popupFontSp)
            inlineEditView?.setTextSize(TypedValue.COMPLEX_UNIT_SP, popupFontSp)
        }
        val selectAllBtn = createSmallSheetTool("সবটুকু") {
            if (isInlineEditMode) {
                inlineEditView?.selectAll()
            } else {
                selectorView?.selectAll()
            }
        }
        toolsRow.addView(fontMinus)
        toolsRow.addView(fontPlus)
        toolsRow.addView(selectAllBtn)
        sheet.addView(toolsRow)

        val statusLine = TextView(context).apply {
            text = "হ্যান্ডেল টেনে অথবা শব্দে ট্যাপ করে অংশ সিলেক্ট করুন"
            setTextColor(Color.parseColor("#FF94A3B8"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f)
            setPadding(dp(4), dp(2), dp(4), dp(6))
        }
        sheetStatusLine = statusLine
        sheet.addView(statusLine)

        val selectorBox = FrameLayout(context).apply {
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#FF080F20"))
                cornerRadius = dpF(16f)
                setStroke(dp(1), Color.parseColor("#444DA3FF"))
            }
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                bottomMargin = dp(8)
            }
        }

        val maxScrollHeight = (context.resources.displayMetrics.heightPixels * 0.28f).toInt()
        val scroll = object : ScrollView(context) {
            override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
                val capped = MeasureSpec.makeMeasureSpec(maxScrollHeight, MeasureSpec.AT_MOST)
                super.onMeasure(widthMeasureSpec, capped)
            }
        }
        selectorScrollView = scroll

        val selector = PartialTextSelectorView(context) { selected ->
            if (!isInlineEditMode) {
                currentSelectedSubstring = selected
                updateSelectedCopyButtonText(selected)
            }
        }
        selector.setTextSizeSp(popupFontSp)
        selectorView = selector
        scroll.addView(selector)
        selectorBox.addView(scroll)

        // Inline EditText for fixing blurry digits/letters before copying
        val editBox = EditText(context).apply {
            visibility = View.GONE
            setTextColor(Color.WHITE)
            setHintTextColor(Color.parseColor("#FF64748B"))
            hint = "এখানে ভুল অক্ষর বা নাম্বার ঠিক করুন..."
            setTextSize(TypedValue.COMPLEX_UNIT_SP, popupFontSp)
            background = null
            setPadding(dp(14), dp(12), dp(14), dp(12))
            gravity = Gravity.TOP or Gravity.START
            inputType = InputType.TYPE_CLASS_TEXT or
                InputType.TYPE_TEXT_FLAG_MULTI_LINE or
                InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
            maxLines = 6
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.WRAP_CONTENT
            )
            addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
                override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
                override fun afterTextChanged(s: Editable?) {
                    if (isInlineEditMode) {
                        val updated = s?.toString().orEmpty()
                        currentPopupText = updated
                        currentSelectedSubstring = updated
                        updateSelectedCopyButtonText(updated)
                    }
                }
            })
        }
        inlineEditView = editBox
        selectorBox.addView(editBox)
        sheet.addView(selectorBox)

        val chipsScroll = HorizontalScrollView(context).apply {
            isHorizontalScrollBarEnabled = false
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                bottomMargin = dp(10)
            }
        }
        wordChipsScroll = chipsScroll
        val chipsLinear = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        wordChipsRow = chipsLinear
        chipsScroll.addView(chipsLinear)
        sheet.addView(chipsScroll)

        val actionRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }

        val copySelected = createSheetActionBtn("অংশ কপি", "#FF00E5C0", "#FF070C18", weight = 1.4f) {
            val activeText = if (isInlineEditMode) {
                inlineEditView?.text?.toString().orEmpty().trim()
            } else {
                currentSelectedSubstring.trim().ifEmpty { currentPopupText.trim() }
            }
            if (activeText.isNotEmpty()) {
                copyToClipboard(activeText)
                Toast.makeText(context, "সিলেক্ট করা অংশ কপি হয়েছে", Toast.LENGTH_SHORT).show()
                closePartialSheet()
            }
        }
        sheetCopySelectedBtn = copySelected

        val copyFull = createSheetActionBtn("পুরো লাইন", "#FF1E2C4A", "#FFFFFFFF", weight = 1.0f) {
            val fullText = if (isInlineEditMode) {
                inlineEditView?.text?.toString().orEmpty()
            } else {
                currentPopupText
            }
            if (fullText.isNotBlank()) {
                copyToClipboard(fullText)
                Toast.makeText(context, "পুরো লেখা কপি হয়েছে", Toast.LENGTH_SHORT).show()
                closePartialSheet()
            }
        }

        val closeBtn = createSheetActionBtn("✕", "#FF4C1628", "#FFFFFFFF", weight = 0.55f) {
            closePartialSheet()
        }

        actionRow.addView(copySelected)
        actionRow.addView(copyFull)
        actionRow.addView(closeBtn)
        sheet.addView(actionRow)

        backdrop.addView(sheet)
        return backdrop
    }

    private fun setInlineEditMode(enabled: Boolean) {
        isInlineEditMode = enabled
        val imm = context.getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager
        if (enabled) {
            selectorScrollView?.visibility = View.GONE
            wordChipsScroll?.visibility = View.GONE
            inlineEditView?.visibility = View.VISIBLE
            inlineEditView?.setText(currentPopupText)
            inlineEditView?.setSelection(currentPopupText.length)
            inlineEditView?.requestFocus()
            editToggleBtn?.text = "✓ সম্পন্ন"
            editToggleBtn?.background = GradientDrawable().apply {
                setColor(Color.parseColor("#FF00E5C0"))
                cornerRadius = dpF(12f)
            }
            editToggleBtn?.setTextColor(Color.parseColor("#FF070C18"))
            sheetStatusLine?.text = "ভুল অক্ষর/ডিজিট ঠিক করে 'অংশ কপি' বা '✓ সম্পন্ন' চাপুন"
            imm?.showSoftInput(inlineEditView, InputMethodManager.SHOW_IMPLICIT)
        } else {
            val edited = inlineEditView?.text?.toString().orEmpty()
            imm?.hideSoftInputFromWindow(inlineEditView?.windowToken, 0)
            inlineEditView?.clearFocus()
            inlineEditView?.visibility = View.GONE
            selectorScrollView?.visibility = View.VISIBLE
            wordChipsScroll?.visibility = View.VISIBLE
            editToggleBtn?.text = "✏️ ঠিক করুন"
            editToggleBtn?.background = GradientDrawable().apply {
                setColor(Color.parseColor("#FF1C3554"))
                cornerRadius = dpF(12f)
                setStroke(dp(1), Color.parseColor("#554DA3FF"))
            }
            editToggleBtn?.setTextColor(Color.parseColor("#FF93C5FD"))
            currentPopupText = edited
            if (popupBlocks.size == 1 && popupMode != LANG_ORIGINAL) {
                popupBlocks[0].translations[popupMode] = edited
                zoomCanvas?.invalidate()
            }
            applyPopupText(edited, "হ্যান্ডেল টেনে অথবা শব্দে ট্যাপ করে অংশ সিলেক্ট করুন")
        }
    }

    private fun createSheetTab(label: String, onClick: () -> Unit): TextView = TextView(context).apply {
        text = label
        gravity = Gravity.CENTER
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f)
        typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        minimumHeight = dp(34)
        maxLines = 1
        setPadding(dp(6), dp(6), dp(6), dp(6))
        layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        setOnClickListener { onClick() }
    }

    private fun createSmallSheetTool(label: String, onClick: () -> Unit): TextView = TextView(context).apply {
        text = label
        gravity = Gravity.CENTER
        setTextColor(Color.WHITE)
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f)
        typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        minimumHeight = dp(34)
        setPadding(dp(9), dp(6), dp(9), dp(6))
        background = GradientDrawable().apply {
            setColor(Color.parseColor("#FF192642"))
            cornerRadius = dpF(12f)
        }
        layoutParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.WRAP_CONTENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply {
            marginStart = dp(4)
        }
        setOnClickListener { onClick() }
    }

    private fun createSheetActionBtn(
        label: String,
        bgHex: String,
        textHex: String,
        weight: Float,
        onClick: () -> Unit
    ): TextView = TextView(context).apply {
        text = label
        gravity = Gravity.CENTER
        setTextColor(Color.parseColor(textHex))
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
        typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        minimumHeight = dp(46)
        maxLines = 1
        ellipsize = TextUtils.TruncateAt.END
        setPadding(dp(8), dp(10), dp(8), dp(10))
        background = GradientDrawable().apply {
            setColor(Color.parseColor(bgHex))
            cornerRadius = dpF(14f)
        }
        layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, weight)
            .apply {
                marginStart = dp(3)
                marginEnd = dp(3)
            }
        setOnClickListener { onClick() }
    }

    private fun openPartialSheet(selectedBlocks: List<DetectedTextBlock>) {
        popupBlocks = selectedBlocks
        popupMode = currentDisplayMode
        if (isInlineEditMode) {
            isInlineEditMode = false
            inlineEditView?.visibility = View.GONE
            selectorScrollView?.visibility = View.VISIBLE
            wordChipsScroll?.visibility = View.VISIBLE
            editToggleBtn?.text = "✏️ ঠিক করুন"
        }
        sheetBackdrop?.visibility = View.VISIBLE
        switchPopupLanguage(popupMode)
    }

    private fun closePartialSheet() {
        popupJob?.cancel()
        popupJob = null
        if (isInlineEditMode) {
            val imm = context.getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager
            imm?.hideSoftInputFromWindow(inlineEditView?.windowToken, 0)
            inlineEditView?.clearFocus()
            isInlineEditMode = false
        }
        sheetBackdrop?.visibility = View.GONE
        zoomCanvas?.clearSelectedHighlight()
    }

    private fun switchPopupLanguage(targetLang: String) {
        popupJob?.cancel()
        if (isInlineEditMode) {
            val imm = context.getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager
            imm?.hideSoftInputFromWindow(inlineEditView?.windowToken, 0)
            isInlineEditMode = false
            inlineEditView?.visibility = View.GONE
            selectorScrollView?.visibility = View.VISIBLE
            wordChipsScroll?.visibility = View.VISIBLE
            editToggleBtn?.text = "✏️ ঠিক করুন"
            editToggleBtn?.background = GradientDrawable().apply {
                setColor(Color.parseColor("#FF1C3554"))
                cornerRadius = dpF(12f)
                setStroke(dp(1), Color.parseColor("#554DA3FF"))
            }
            editToggleBtn?.setTextColor(Color.parseColor("#FF93C5FD"))
        }

        popupMode = targetLang
        updateSheetTabStyles()

        if (popupBlocks.isEmpty()) return

        if (targetLang == LANG_ORIGINAL) {
            val orig = popupBlocks.joinToString("\n") { it.originalText }
            applyPopupText(orig, "মূল লেখা — শব্দে ট্যাপ বা হ্যান্ডেল টেনে সিলেক্ট করুন")
            return
        }

        if (!GoogleTranslateClient.needsNetworkForAny(popupBlocks, targetLang)) {
            val text = popupBlocks.joinToString("\n") { it.textFor(targetLang) }
            val hint = if (targetLang == LANG_ENGLISH) {
                "English — Drag handles or tap a word chip"
            } else {
                "বাংলা — হ্যান্ডেল টেনে বা শব্দে ট্যাপ করে কপি করুন"
            }
            applyPopupText(text, hint)
            return
        }

        sheetStatusLine?.text = if (targetLang == LANG_ENGLISH) {
            "Translating this line to English..."
        } else {
            "বাংলায় অনুবাদ করা হচ্ছে..."
        }

        popupJob = uiScope.launch {
            GoogleTranslateClient.translateBlocks(popupBlocks, targetLang)
            if (popupMode == targetLang && sheetBackdrop?.visibility == View.VISIBLE) {
                val translated = popupBlocks.joinToString("\n") { it.textFor(targetLang) }
                val hint = if (targetLang == LANG_ENGLISH) {
                    "English ready — Drag handles or tap a word chip"
                } else {
                    "বাংলা প্রস্তুত — হ্যান্ডেল টেনে বা শব্দে ট্যাপ করে কপি করুন"
                }
                applyPopupText(translated, hint)
                zoomCanvas?.invalidate()
            }
        }
    }

    private fun applyPopupText(text: String, hint: String) {
        currentPopupText = text
        sheetStatusLine?.text = hint
        selectorView?.setText(text, selectAllInitially = true)
        rebuildWordChips(text)
    }

    private fun rebuildWordChips(text: String) {
        val row = wordChipsRow ?: return
        row.removeAllViews()
        if (text.isBlank()) return

        val matches = Regex("\\S+").findAll(text).take(40).toList()
        for (match in matches) {
            val word = match.value
            val start = match.range.first
            val end = match.range.last + 1
            val chip = TextView(context).apply {
                this.text = word
                setTextColor(Color.parseColor("#FFE2E8F0"))
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
                minimumHeight = dp(36)
                gravity = Gravity.CENTER
                setPadding(dp(12), dp(6), dp(12), dp(6))
                background = GradientDrawable().apply {
                    setColor(Color.parseColor("#FF16233E"))
                    cornerRadius = dpF(16f)
                    setStroke(dp(1), Color.parseColor("#5500E5C0"))
                }
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply {
                    marginEnd = dp(6)
                }
                setOnClickListener {
                    selectorView?.selectRange(start, end)
                }
            }
            row.addView(chip)
        }
    }

    private fun updateSelectedCopyButtonText(selected: String) {
        val trimmedLen = selected.trim().length
        sheetCopySelectedBtn?.text = if (trimmedLen > 0) {
            if (popupMode == LANG_ENGLISH) "Copy Selection" else "অংশ কপি"
        } else {
            if (popupMode == LANG_ENGLISH) "Copy Line" else "পুরো লাইন"
        }
    }

    private fun updateSheetTabStyles() {
        applySegmentStyle(sheetTabBn, popupMode == LANG_BANGLA, "#FF00E5C0", "#FF070C18")
        applySegmentStyle(sheetTabEn, popupMode == LANG_ENGLISH, "#FF4DA3FF", "#FF070C18")
        applySegmentStyle(sheetTabOrig, popupMode == LANG_ORIGINAL, "#FFCBD5E1", "#FF070C18")
    }

    private fun copyToClipboard(text: String) {
        val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        clipboard.setPrimaryClip(ClipData.newPlainText("Bangla Quick Assist", text))
    }

    private fun toBanglaDigits(input: String): String {
        val digits = charArrayOf('০', '১', '২', '৩', '৪', '৫', '৬', '৭', '৮', '৯')
        return input.map { ch -> if (ch in '0'..'9') digits[ch - '0'] else ch }.joinToString("")
    }

    fun dismiss() {
        if (dismissed) return
        dismissed = true
        mainHandler.post {
            languageSwitchJob?.cancel()
            superScanJob?.cancel()
            popupJob?.cancel()
            uiScope.cancel()
            val imm = context.getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager
            imm?.hideSoftInputFromWindow(inlineEditView?.windowToken, 0)
            rootView?.let { view ->
                try {
                    windowManager.removeView(view)
                } catch (_: Exception) {
                }
            }
            rootView = null
            zoomCanvas = null
            sheetBackdrop = null
            lastSharpenedCrop?.let {
                if (!it.isRecycled) it.recycle()
            }
            lastSharpenedCrop = null
            for (block in blocks) {
                block.visualStyle.recyclePatches()
            }
            blocks = emptyList()
            if (!screenshot.isRecycled) {
                screenshot.recycle()
            }
        }
    }

    private fun getNavigationBarHeight(): Int {
        val resId = context.resources.getIdentifier("navigation_bar_height", "dimen", "android")
        return if (resId > 0) context.resources.getDimensionPixelSize(resId) else dp(24)
    }
}
