package com.example

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.WindowManager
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
import kotlin.math.roundToInt

class ScreenTranslateOverlayView(
    private val context: Context,
    private val screenshot: Bitmap,
    initialTargetLang: String,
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
    private var zoomLabelView: TextView? = null
    private var multiToggleBtn: TextView? = null
    private var multiConfirmChip: TextView? = null

    // Top 3-way segmented tabs
    private var topTabBn: TextView? = null
    private var topTabEn: TextView? = null
    private var topTabOrig: TextView? = null

    // Partial Copy Bottom Sheet
    private var sheetBackdrop: FrameLayout? = null
    private var sheetContainer: LinearLayout? = null
    private var sheetTabBn: TextView? = null
    private var sheetTabEn: TextView? = null
    private var sheetTabOrig: TextView? = null
    private var sheetStatusLine: TextView? = null
    private var selectorView: PartialTextSelectorView? = null
    private var wordChipsRow: LinearLayout? = null
    private var sheetCopySelectedBtn: TextView? = null

    private var blocks: List<DetectedTextBlock> = emptyList()
    private var currentDisplayMode: String = initialTargetLang
    private var languageSwitchJob: Job? = null

    // Popup state
    private var popupBlocks: List<DetectedTextBlock> = emptyList()
    private var popupMode: String = initialTargetLang
    private var popupFontSp: Float = 20f
    private var popupJob: Job? = null
    private var currentPopupText: String = ""
    private var currentSelectedSubstring: String = ""
    private var topStackView: LinearLayout? = null
    private var bottomWrapperView: LinearLayout? = null
    private var chromeVisible = true
    private var dismissed = false

    fun show() {
        if (rootView != null || dismissed) return

        val container = object : FrameLayout(context) {
            override fun dispatchKeyEvent(event: KeyEvent): Boolean {
                if (event.keyCode == KeyEvent.KEYCODE_BACK && event.action == KeyEvent.ACTION_UP) {
                    when {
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

        // 1. Zoomable 5x Canvas (seamless local fills + sharp vector text + multi-line selection)
        val canvas = ZoomableTranslateCanvasView(
            context = context,
            screenshot = screenshot,
            onSingleBlockTap = { block ->
                openPartialSheet(listOf(block))
            },
            onEmptySpaceTap = {
                setChromeVisible(!chromeVisible)
            },
            onMultiSelectionChanged = { count ->
                updateMultiConfirmChip(count)
            },
            onZoomChanged = { scale ->
                updateZoomLabel(scale)
            }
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

        // 2. Top Floating 3-Way Language Switcher Pill + Status Badge (compact & translucent)
        val topStack = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.WRAP_CONTENT,
                Gravity.TOP
            ).apply {
                topMargin = getStatusBarHeight() + dp(6)
            }
        }
        topStackView = topStack
        topStack.addView(buildTopLanguageSwitcher())
        val badge = TextView(context).apply {
            text = if (currentDisplayMode == LANG_ENGLISH) "Scanning screen..." else "স্ক্রিন স্ক্যান করা হচ্ছে..."
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f)
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            setPadding(dp(12), dp(5), dp(12), dp(5))
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#C80E172E"))
                cornerRadius = dpF(14f)
            }
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                topMargin = dp(6)
            }
        }
        statusBadge = badge
        topStack.addView(badge)
        container.addView(topStack)

        // 3. Bottom wrapper: Multi-select confirm chip + Compact Control Bar
        val bottomWrapper = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            val navH = getNavigationBarHeight()
            setPadding(dp(10), dp(4), dp(10), navH + dp(8))
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.WRAP_CONTENT,
                Gravity.BOTTOM
            )
        }
        bottomWrapperView = bottomWrapper

        val confirmChip = TextView(context).apply {
            visibility = View.GONE
            text = "অংশ বেছে নিন"
            setTextColor(Color.parseColor("#FF070C18"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f)
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            gravity = Gravity.CENTER
            minimumHeight = dp(44)
            setPadding(dp(20), dp(10), dp(20), dp(10))
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#FFF59E0B"))
                cornerRadius = dpF(22f)
            }
            elevation = dpF(10f)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                bottomMargin = dp(8)
            }
            setOnClickListener {
                val selected = zoomCanvas?.getSelectedMultiBlocks().orEmpty()
                if (selected.isNotEmpty()) {
                    openPartialSheet(selected)
                }
            }
        }
        multiConfirmChip = confirmChip
        bottomWrapper.addView(confirmChip)

        bottomWrapper.addView(buildCompactBottomBar())
        container.addView(bottomWrapper)

        // 4. Infinix-style Partial Copy Bottom Sheet (overlaid when a box is tapped)
        val sheetOverlay = buildPartialCopySheet()
        sheetOverlay.visibility = View.GONE
        sheetBackdrop = sheetOverlay
        container.addView(sheetOverlay)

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
            updateTopTabStyles()
            updateZoomLabel(1.0f)
        } catch (_: Exception) {
            rootView = null
            onDismissRequest()
        }
    }

    private fun buildTopLanguageSwitcher(): LinearLayout {
        val pill = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(3), dp(3), dp(3), dp(3))
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#BF0B1326"))
                cornerRadius = dpF(22f)
                setStroke(dp(1), Color.parseColor("#40FFFFFF"))
            }
            elevation = dpF(8f)
        }

        val tabBn = createTopTab("বাংলা") { switchScreenLanguage(LANG_BANGLA) }
        val tabEn = createTopTab("English") { switchScreenLanguage(LANG_ENGLISH) }
        val tabOrig = createTopTab("মূল") { switchScreenLanguage(LANG_ORIGINAL) }

        topTabBn = tabBn
        topTabEn = tabEn
        topTabOrig = tabOrig

        pill.addView(tabBn)
        pill.addView(tabEn)
        pill.addView(tabOrig)
        return pill
    }

    private fun createTopTab(label: String, onClick: () -> Unit): TextView = TextView(context).apply {
        text = label
        gravity = Gravity.CENTER
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
        typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        minimumWidth = dp(58)
        minimumHeight = dp(34)
        setPadding(dp(12), dp(6), dp(12), dp(6))
        setOnClickListener { onClick() }
    }

    private fun updateTopTabStyles() {
        applySegmentStyle(topTabBn, currentDisplayMode == LANG_BANGLA, "#FF00E5C0", "#FF070C18")
        applySegmentStyle(topTabEn, currentDisplayMode == LANG_ENGLISH, "#FF4DA3FF", "#FF070C18")
        applySegmentStyle(topTabOrig, currentDisplayMode == LANG_ORIGINAL, "#FFCBD5E1", "#FF070C18")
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
                cornerRadius = dpF(20f)
            }
        } else {
            null
        }
    }

    private fun buildCompactBottomBar(): LinearLayout {
        val bar = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(3), dp(3), dp(3), dp(3))
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#BF0B1326"))
                cornerRadius = dpF(22f)
                setStroke(dp(1), Color.parseColor("#40FFFFFF"))
            }
            elevation = dpF(8f)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
        }

        // [ - ] [ 100% ] [ + ]
        val zoomOut = createCompactBarBtn("−", "#FF1A2540", weight = 0.72f) {
            zoomCanvas?.zoomOut()
        }
        val zoomTxt = createCompactBarBtn("১০০%", "#FF111B33", weight = 0.95f) {
            zoomCanvas?.resetZoom()
        }
        zoomLabelView = zoomTxt
        val zoomIn = createCompactBarBtn("+", "#FF1A2540", weight = 0.72f) {
            zoomCanvas?.zoomIn()
        }

        val divider = View(context).apply {
            setBackgroundColor(Color.parseColor("#33FFFFFF"))
            layoutParams = LinearLayout.LayoutParams(dp(1), dp(22)).apply {
                marginStart = dp(2)
                marginEnd = dp(2)
            }
        }

        val multiBtn = createCompactBarBtn("বহু-লাইন", "#FF1A2540", weight = 1.25f) {
            val next = !(zoomCanvas?.isMultiSelectMode() ?: false)
            toggleMultiSelectMode(next)
        }
        multiToggleBtn = multiBtn

        val copyAllBtn = createCompactBarBtn("সব কপি", "#FF0A3B38", weight = 1.15f) {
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

        val closeBtn = createCompactBarBtn("✕", "#FF4C1628", weight = 0.78f) {
            onDismissRequest()
        }

        bar.addView(zoomOut)
        bar.addView(zoomTxt)
        bar.addView(zoomIn)
        bar.addView(divider)
        bar.addView(multiBtn)
        bar.addView(copyAllBtn)
        bar.addView(closeBtn)
        return bar
    }

    private fun createCompactBarBtn(
        label: String,
        bgHex: String,
        weight: Float,
        onClick: () -> Unit
    ): TextView = TextView(context).apply {
        text = label
        gravity = Gravity.CENTER
        setTextColor(Color.WHITE)
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
        typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        minimumHeight = dp(44)
        maxLines = 1
        ellipsize = TextUtils.TruncateAt.END
        setPadding(dp(4), dp(8), dp(4), dp(8))
        background = GradientDrawable().apply {
            setColor(Color.parseColor(bgHex))
            cornerRadius = dpF(18f)
        }
        layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, weight)
            .apply {
                marginStart = dp(2)
                marginEnd = dp(2)
            }
        setOnClickListener { onClick() }
    }

    private fun toggleMultiSelectMode(enabled: Boolean) {
        zoomCanvas?.setMultiSelectMode(enabled)
        multiToggleBtn?.background = GradientDrawable().apply {
            setColor(Color.parseColor(if (enabled) "#FFF59E0B" else "#FF1A2540"))
            cornerRadius = dpF(18f)
        }
        multiToggleBtn?.setTextColor(
            if (enabled) Color.parseColor("#FF070C18") else Color.WHITE
        )
        if (!enabled) {
            multiConfirmChip?.visibility = View.GONE
        } else {
            showStatusMessage("কপি করতে ২ বা ততোধিক লাইনে ট্যাপ করুন", autoHideMs = 2600L)
        }
    }

    private fun updateMultiConfirmChip(count: Int) {
        val chip = multiConfirmChip ?: return
        if (count > 0 && zoomCanvas?.isMultiSelectMode() == true) {
            val countStr = if (currentDisplayMode == LANG_ENGLISH) "$count" else toBanglaDigits(count.toString())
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
        val top = topStackView
        val bottom = bottomWrapperView
        if (visible) {
            top?.visibility = View.VISIBLE
            bottom?.visibility = View.VISIBLE
            top?.animate()?.alpha(1f)?.translationY(0f)?.setDuration(180L)?.start()
            bottom?.animate()?.alpha(1f)?.translationY(0f)?.setDuration(180L)?.start()
        } else {
            top?.animate()?.alpha(0f)?.translationY(-dpF(20f))?.setDuration(180L)
                ?.withEndAction { if (!chromeVisible) top.visibility = View.GONE }?.start()
            bottom?.animate()?.alpha(0f)?.translationY(dpF(20f))?.setDuration(180L)
                ?.withEndAction { if (!chromeVisible) bottom.visibility = View.GONE }?.start()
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
                    LANG_ENGLISH -> "English ready • Pinch to zoom • Tap to select"
                    else -> "বাংলা অনুবাদ প্রস্তুত • জুম বা ট্যাপ করে কপি করুন"
                }
                showStatusMessage(msg, autoHideMs = 2200L)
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
                        badge.animate().alpha(0f).setDuration(250L).withEndAction {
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
        updateTopTabStyles()
        updateZoomLabel(zoomCanvas?.getCurrentScale() ?: 1.0f)

        // Preserve zoom & pan strictly — only swap display mode on the canvas!
        if (targetLang == LANG_ORIGINAL) {
            zoomCanvas?.stopGlow()
            zoomCanvas?.setDisplayMode(LANG_ORIGINAL)
            showStatusMessage("Original screenshot", autoHideMs = 1200L)
            return
        }

        if (blocks.isEmpty()) {
            zoomCanvas?.setDisplayMode(targetLang)
            return
        }

        val needsNetwork = GoogleTranslateClient.needsNetworkForAny(blocks, targetLang)
        if (!needsNetwork) {
            // Instant 0ms toggle from cache!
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
    // INFINIX-STYLE PARTIAL COPY BOTTOM SHEET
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
        sheetContainer = sheet

        // Drag indicator bar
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

        // Row 1: Per-line Language Tabs + A- / A+ + Select All
        val topControlRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                bottomMargin = dp(6)
            }
        }

        val tabGroup = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#FF070C18"))
                cornerRadius = dpF(16f)
            }
            setPadding(dp(3), dp(3), dp(3), dp(3))
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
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
        topControlRow.addView(tabGroup)

        val fontMinus = createSmallSheetTool("A−") {
            popupFontSp = (popupFontSp - 2f).coerceAtLeast(18f)
            selectorView?.setTextSizeSp(popupFontSp)
        }
        val fontPlus = createSmallSheetTool("A+") {
            popupFontSp = (popupFontSp + 2f).coerceAtMost(32f)
            selectorView?.setTextSizeSp(popupFontSp)
        }
        val selectAllBtn = createSmallSheetTool("সবটুকু") {
            selectorView?.selectAll()
        }
        topControlRow.addView(fontMinus)
        topControlRow.addView(fontPlus)
        topControlRow.addView(selectAllBtn)
        sheet.addView(topControlRow)

        val statusLine = TextView(context).apply {
            text = "হ্যান্ডেল টেনে অথবা শব্দে ট্যাপ করে অংশ সিলেক্ট করুন"
            setTextColor(Color.parseColor("#FF94A3B8"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f)
            setPadding(dp(4), dp(2), dp(4), dp(6))
        }
        sheetStatusLine = statusLine
        sheet.addView(statusLine)

        // Crash-free PartialTextSelectorView inside capped ScrollView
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

        val maxScrollHeight = (context.resources.displayMetrics.heightPixels * 0.30f).toInt()
        val scroll = object : ScrollView(context) {
            override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
                val capped = MeasureSpec.makeMeasureSpec(maxScrollHeight, MeasureSpec.AT_MOST)
                super.onMeasure(widthMeasureSpec, capped)
            }
        }

        val selector = PartialTextSelectorView(context) { selected ->
            currentSelectedSubstring = selected
            updateSelectedCopyButtonText(selected)
        }
        selector.setTextSizeSp(popupFontSp)
        selectorView = selector
        scroll.addView(selector)
        selectorBox.addView(scroll)
        sheet.addView(selectorBox)

        // 1-Tap Word Chips Row
        val chipsScroll = HorizontalScrollView(context).apply {
            isHorizontalScrollBarEnabled = false
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                bottomMargin = dp(10)
            }
        }
        val chipsLinear = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        wordChipsRow = chipsLinear
        chipsScroll.addView(chipsLinear)
        sheet.addView(chipsScroll)

        // Bottom Copy Action Row
        val actionRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }

        val copySelected = createSheetActionBtn("অংশ কপি", "#FF00E5C0", "#FF070C18", weight = 1.4f) {
            val toCopy = currentSelectedSubstring.trim().ifEmpty { currentPopupText.trim() }
            if (toCopy.isNotEmpty()) {
                copyToClipboard(toCopy)
                Toast.makeText(context, "সিলেক্ট করা অংশ কপি হয়েছে", Toast.LENGTH_SHORT).show()
                closePartialSheet()
            }
        }
        sheetCopySelectedBtn = copySelected

        val copyFull = createSheetActionBtn("পুরো লাইন", "#FF1E2C4A", "#FFFFFFFF", weight = 1.0f) {
            if (currentPopupText.isNotBlank()) {
                copyToClipboard(currentPopupText)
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
        setPadding(dp(8), dp(6), dp(8), dp(6))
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
        sheetBackdrop?.visibility = View.VISIBLE
        switchPopupLanguage(popupMode)
    }

    private fun closePartialSheet() {
        popupJob?.cancel()
        popupJob = null
        sheetBackdrop?.visibility = View.GONE
        zoomCanvas?.clearSelectedHighlight()
    }

    private fun switchPopupLanguage(targetLang: String) {
        popupJob?.cancel()
        popupMode = targetLang
        updateSheetTabStyles()

        if (popupBlocks.isEmpty()) return

        if (targetLang == LANG_ORIGINAL) {
            val orig = popupBlocks.joinToString("\n") { it.originalText }
            applyPopupText(orig, "মূল লেখা — শব্দে ট্যাপ বা হ্যান্ডেল টেনে সিলেক্ট করুন")
            return
        }

        // Check if every popup block already has a cached translation
        val needsNet = GoogleTranslateClient.needsNetworkForAny(popupBlocks, targetLang)
        if (!needsNet) {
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
                // Also refresh main canvas cache silently if user switches later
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

        // Extract clickable words/numbers keeping their exact index spans in text
        val tokenRegex = Regex("\\S+")
        val matches = tokenRegex.findAll(text).take(40).toList()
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
            popupJob?.cancel()
            uiScope.cancel()
            rootView?.let { view ->
                try {
                    windowManager.removeView(view)
                } catch (_: Exception) {
                }
            }
            rootView = null
            zoomCanvas = null
            sheetBackdrop = null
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
}
