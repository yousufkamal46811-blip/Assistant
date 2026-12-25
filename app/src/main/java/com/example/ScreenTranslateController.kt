package com.example

import android.accessibilityservice.AccessibilityService
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Rect
import android.hardware.HardwareBuffer
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.view.Display
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.Toast
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.chinese.ChineseTextRecognizerOptions
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlin.coroutines.resume
import kotlin.math.max
import kotlin.math.min

object ScreenTranslateController {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val mainHandler = Handler(Looper.getMainLooper())
    private var activeJob: Job? = null
    private var activeOverlay: ScreenTranslateOverlayView? = null
    private val chineseRecognizer by lazy {
        TextRecognition.getClient(ChineseTextRecognizerOptions.Builder().build())
    }

    fun isOverlayShowing(): Boolean = activeOverlay != null

    fun dismissOverlay() {
        activeJob?.cancel()
        activeJob = null
        val overlay = activeOverlay
        activeOverlay = null
        overlay?.dismiss()
        QuickAccessibilityService.instance?.restoreEdgeDotIfEnabled()
    }

    fun startScreenTranslate(context: Context, extraDelayMs: Long = 0L) {
        val appContext = context.applicationContext
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) {
            mainHandler.post {
                Toast.makeText(
                    appContext,
                    "স্ক্রিন ট্রান্সলেটের জন্য Android 11 বা নতুন ভার্সন প্রয়োজন",
                    Toast.LENGTH_LONG
                ).show()
            }
            return
        }

        val service = QuickAccessibilityService.instance
        if (service == null) {
            mainHandler.post {
                Toast.makeText(
                    appContext,
                    "প্রথমে Accessibility সার্ভিস চালু করুন",
                    Toast.LENGTH_LONG
                ).show()
            }
            return
        }

        if (!Settings.canDrawOverlays(appContext)) {
            mainHandler.post {
                Toast.makeText(
                    appContext,
                    "প্রথমে স্ক্রিন ওভারলে পারমিশন দিন",
                    Toast.LENGTH_LONG
                ).show()
            }
            return
        }

        activeJob?.cancel()
        activeOverlay?.dismiss()
        activeOverlay = null

        val targetLang = PrefsHelper.getDefaultTargetLang(appContext)

        activeJob = scope.launch {
            try {
                // Hide tiny Edge Dot for 90ms so it never shows inside screenshot
                service.setEdgeDotTemporarilyHidden(true)
                if (extraDelayMs > 0L) {
                    delay(extraDelayMs)
                }
                delay(90L)

                // Capture visible Accessibility nodes (Cyrillic, Chinese, English, Arabic, etc.) + screenshot
                val accessibilityBlocks = collectAccessibilityBlocks(service)
                val bitmap = captureScreenBitmap(service)

                if (bitmap == null) {
                    service.restoreEdgeDotIfEnabled()
                    Toast.makeText(
                        appContext,
                        "স্ক্রিনশট নেওয়া যায়নি, আবার চেষ্টা করুন",
                        Toast.LENGTH_SHORT
                    ).show()
                    return@launch
                }

                // Immediately show frozen screenshot overlay with top language switcher & loading badge
                val overlay = ScreenTranslateOverlayView(
                    context = service,
                    screenshot = bitmap,
                    initialTargetLang = targetLang,
                    onDismissRequest = { dismissOverlay() }
                )
                activeOverlay = overlay
                overlay.show()

                // Run ML Kit Chinese + Latin OCR on the software ARGB_8888 Bitmap
                val ocrBlocks = withContext(Dispatchers.Default) {
                    runChineseLatinOcr(bitmap)
                }

                // Merge non-overlapping rects (IoU < 0.5) — do NOT drop any script!
                val mergedBlocks = withContext(Dispatchers.Default) {
                    mergeAllScriptBlocks(ocrBlocks, accessibilityBlocks, bitmap.width, bitmap.height)
                }

                if (mergedBlocks.isEmpty()) {
                    overlay.showStatusMessage(
                        if (targetLang == LANG_ENGLISH) "No text detected on screen"
                        else "স্ক্রিনে কোনো লেখা পাওয়া যায়নি"
                    )
                    return@launch
                }

                overlay.setDetectedBlocks(mergedBlocks)
                overlay.showStatusMessage(
                    if (targetLang == LANG_ENGLISH) "Translating to English..."
                    else "বাংলায় অনুবাদ করা হচ্ছে..."
                )

                GoogleTranslateClient.translateBlocks(mergedBlocks, targetLang)
                overlay.onLanguageTranslationFinished(targetLang)
            } catch (_: kotlinx.coroutines.CancellationException) {
                // Closed by user or superseded by new capture
            } catch (_: Exception) {
                activeOverlay?.showStatusMessage("অনুবাদে সমস্যা হয়েছে, ইন্টারনেট চেক করুন")
            }
        }
    }

    private suspend fun captureScreenBitmap(service: QuickAccessibilityService): Bitmap? =
        suspendCancellableCoroutine { cont ->
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) {
                if (cont.isActive) cont.resume(null)
                return@suspendCancellableCoroutine
            }
            try {
                service.takeScreenshot(
                    Display.DEFAULT_DISPLAY,
                    service.mainExecutor,
                    object : AccessibilityService.TakeScreenshotCallback {
                        override fun onSuccess(screenshot: AccessibilityService.ScreenshotResult) {
                            var hardwareBuffer: HardwareBuffer? = null
                            val softwareBitmap = try {
                                hardwareBuffer = screenshot.hardwareBuffer
                                val wrapped = Bitmap.wrapHardwareBuffer(
                                    hardwareBuffer,
                                    screenshot.colorSpace
                                )
                                val copied = wrapped?.copy(Bitmap.Config.ARGB_8888, false)
                                wrapped?.recycle()
                                copied
                            } catch (_: Exception) {
                                null
                            } finally {
                                try {
                                    hardwareBuffer?.close()
                                } catch (_: Exception) {
                                }
                            }
                            if (cont.isActive) cont.resume(softwareBitmap)
                        }

                        override fun onFailure(errorCode: Int) {
                            if (cont.isActive) cont.resume(null)
                        }
                    }
                )
            } catch (_: Exception) {
                if (cont.isActive) cont.resume(null)
            }
        }

    private fun collectAccessibilityBlocks(service: QuickAccessibilityService): List<DetectedTextBlock> {
        val results = mutableListOf<DetectedTextBlock>()
        val seen = mutableSetOf<String>()
        var nextId = 10_000
        try {
            val windows = service.windows ?: emptyList()
            for (window in windows) {
                val root = window.root ?: continue
                if (root.packageName == service.packageName) continue
                traverseNode(root, results, seen) { nextId++ }
            }
            if (results.isEmpty()) {
                val activeRoot = service.rootInActiveWindow
                if (activeRoot != null && activeRoot.packageName != service.packageName) {
                    traverseNode(activeRoot, results, seen) { nextId++ }
                }
            }
        } catch (_: Exception) {
        }
        return results
    }

    private fun traverseNode(
        node: AccessibilityNodeInfo,
        out: MutableList<DetectedTextBlock>,
        seen: MutableSet<String>,
        idProvider: () -> Int
    ) {
        if (!node.isVisibleToUser) return
        val primaryText = node.text?.toString()?.trim().orEmpty()
        val fallbackDesc = node.contentDescription?.toString()?.trim().orEmpty()
        val rawText = if (primaryText.isNotEmpty()) primaryText else fallbackDesc

        if (rawText.isNotEmpty() && containsMeaningfulContent(rawText)) {
            val rect = Rect()
            node.getBoundsInScreen(rect)
            if (rect.width() >= 14 && rect.height() >= 12) {
                val normalized = rawText.replace(Regex("\\s+"), " ").trim()
                val key = "${rect.left / 10}_${rect.top / 10}_$normalized"
                if (seen.add(key)) {
                    out.add(
                        DetectedTextBlock(
                            id = idProvider(),
                            originalText = normalized,
                            bounds = rect,
                            fromOcr = false
                        )
                    )
                }
            }
        }

        val childCount = node.childCount
        for (i in 0 until childCount) {
            val child = node.getChild(i) ?: continue
            traverseNode(child, out, seen, idProvider)
        }
    }

    private suspend fun runChineseLatinOcr(bitmap: Bitmap): List<DetectedTextBlock> =
        suspendCancellableCoroutine { cont ->
            val inputImage = InputImage.fromBitmap(bitmap, 0)
            chineseRecognizer.process(inputImage)
                .addOnSuccessListener { visionText ->
                    val out = mutableListOf<DetectedTextBlock>()
                    var id = 1
                    for (block in visionText.textBlocks) {
                        for (line in block.lines) {
                            val text = line.text.trim()
                            val box = line.boundingBox ?: continue
                            if (text.isNotEmpty() && containsMeaningfulContent(text) &&
                                box.width() >= 14 && box.height() >= 10
                            ) {
                                out.add(
                                    DetectedTextBlock(
                                        id = id++,
                                        originalText = text.replace(Regex("\\s+"), " ").trim(),
                                        bounds = Rect(box),
                                        fromOcr = true
                                    )
                                )
                            }
                        }
                    }
                    if (cont.isActive) cont.resume(out)
                }
                .addOnFailureListener {
                    if (cont.isActive) cont.resume(emptyList())
                }
        }

    private fun mergeAllScriptBlocks(
        ocrBlocks: List<DetectedTextBlock>,
        a11yBlocks: List<DetectedTextBlock>,
        screenWidth: Int,
        screenHeight: Int
    ): List<DetectedTextBlock> {
        val merged = mutableListOf<DetectedTextBlock>()
        var nextId = 1

        // Keep Accessibility blocks with exact Russian/Chinese/Bangla/Arabic text first when bounds are compact
        val validA11y = a11yBlocks.filter { block ->
            val clamped = clampRect(block.bounds, screenWidth, screenHeight)
            clamped.width() >= 14 && clamped.height() >= 12 &&
                clamped.height() <= screenHeight * 0.45f
        }

        // Prioritize ML Kit OCR lines for clean visual line bounding boxes,
        // EXCEPT when an overlapping Accessibility node holds Cyrillic/Bangla/Arabic text
        // (since Chinese OCR can misread Cyrillic as Latin look-alikes!)
        for (ocr in ocrBlocks) {
            val clamped = clampRect(ocr.bounds, screenWidth, screenHeight)
            if (clamped.width() < 14 || clamped.height() < 10) continue

            val betterA11y = validA11y.firstOrNull { a11y ->
                val aRect = clampRect(a11y.bounds, screenWidth, screenHeight)
                hasNonLatinUnicodeScript(a11y.originalText) &&
                    !hasChineseScript(ocr.originalText) &&
                    computeIoU(clamped, aRect) >= 0.35f
            }
            if (betterA11y != null) {
                continue
            }
            merged.add(ocr.copy(id = nextId++, bounds = clamped))
        }

        // Merge all non-overlapping Accessibility nodes (IoU < 0.5)
        for (a11y in validA11y) {
            val clamped = clampRect(a11y.bounds, screenWidth, screenHeight)
            val overlaps = merged.any { existing ->
                computeIoU(existing.bounds, clamped) >= 0.5f ||
                    (computeIoMin(existing.bounds, clamped) >= 0.72f &&
                        existing.originalText == a11y.originalText)
            }
            if (!overlaps) {
                merged.add(a11y.copy(id = nextId++, bounds = clamped))
            }
        }

        return merged.sortedWith(compareBy({ it.bounds.top / 20 }, { it.bounds.left }))
            .take(80)
    }

    private fun clampRect(rect: Rect, width: Int, height: Int): Rect = Rect(
        rect.left.coerceIn(0, max(0, width - 1)),
        rect.top.coerceIn(0, max(0, height - 1)),
        rect.right.coerceIn(1, max(1, width)),
        rect.bottom.coerceIn(1, max(1, height))
    )

    private fun computeIoU(a: Rect, b: Rect): Float {
        val left = max(a.left, b.left)
        val top = max(a.top, b.top)
        val right = min(a.right, b.right)
        val bottom = min(a.bottom, b.bottom)
        if (right <= left || bottom <= top) return 0f
        val intersection = (right - left).toFloat() * (bottom - top).toFloat()
        val areaA = max(1, a.width()).toFloat() * max(1, a.height()).toFloat()
        val areaB = max(1, b.width()).toFloat() * max(1, b.height()).toFloat()
        val union = areaA + areaB - intersection
        return if (union <= 0f) 0f else intersection / union
    }

    private fun computeIoMin(a: Rect, b: Rect): Float {
        val left = max(a.left, b.left)
        val top = max(a.top, b.top)
        val right = min(a.right, b.right)
        val bottom = min(a.bottom, b.bottom)
        if (right <= left || bottom <= top) return 0f
        val intersection = (right - left).toFloat() * (bottom - top).toFloat()
        val areaA = max(1, a.width()).toFloat() * max(1, a.height()).toFloat()
        val areaB = max(1, b.width()).toFloat() * max(1, b.height()).toFloat()
        return intersection / min(areaA, areaB)
    }

    private fun containsMeaningfulContent(text: String): Boolean =
        text.any { it.isLetterOrDigit() }

    private fun hasNonLatinUnicodeScript(text: String): Boolean =
        text.any { ch ->
            ch.code in 0x0400..0x04FF || // Cyrillic (Russian)
                ch.code in 0x0980..0x09FF || // Bangla
                ch.code in 0x0600..0x06FF || // Arabic
                ch.code in 0x0900..0x097F // Devanagari (Hindi)
        }

    private fun hasChineseScript(text: String): Boolean =
        text.any { ch ->
            ch.code in 0x4E00..0x9FFF || ch.code in 0x3400..0x4DBF
        }
}
