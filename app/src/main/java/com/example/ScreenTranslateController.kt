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
        QuickAccessibilityService.instance?.restoreFloatingPillIfEnabled()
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

        // Cancel any previous run and remove existing overlay before capturing fresh frame
        activeJob?.cancel()
        activeOverlay?.dismiss()
        activeOverlay = null

        activeJob = scope.launch {
            try {
                // Hide floating quick pill so it never appears inside the screenshot
                service.setFloatingPillTemporarilyHidden(true)
                if (extraDelayMs > 0L) {
                    delay(extraDelayMs)
                }
                delay(80L)

                // Simultaneously read visible Accessibility text nodes & take silent screenshot
                val accessibilityBlocks = collectAccessibilityBlocks(service)
                val bitmap = captureScreenBitmap(service)

                // Keep pill hidden while translation overlay is visible
                if (bitmap == null) {
                    service.restoreFloatingPillIfEnabled()
                    Toast.makeText(
                        appContext,
                        "স্ক্রিনশট নেওয়া যায়নি, আবার চেষ্টা করুন",
                        Toast.LENGTH_SHORT
                    ).show()
                    return@launch
                }

                // Immediately show frozen screenshot overlay with glowing border + loading chip
                val overlay = ScreenTranslateOverlayView(
                    context = service,
                    screenshot = bitmap,
                    onDismissRequest = { dismissOverlay() },
                    onVoiceCommandRequest = {
                        dismissOverlay()
                        mainHandler.postDelayed({
                            InstantShortcutManager.startGeneralVoiceCommand(service)
                        }, 180L)
                    }
                )
                activeOverlay = overlay
                overlay.show()

                // Run bundled ML Kit OCR (Chinese + English/Latin) on captured Bitmap
                val ocrBlocks = withContext(Dispatchers.Default) {
                    runChineseLatinOcr(bitmap)
                }

                // Merge ML Kit + non-overlapping Accessibility text blocks, skipping pure Bangla
                val mergedBlocks = withContext(Dispatchers.Default) {
                    mergeAndFilterBlocks(ocrBlocks, accessibilityBlocks, bitmap.width, bitmap.height)
                }

                if (mergedBlocks.isEmpty()) {
                    overlay.showMessage("স্ক্রিনে অনুবাদযোগ্য লেখা পাওয়া যায়নি")
                    return@launch
                }

                overlay.setStatus("বাংলায় অনুবাদ করা হচ্ছে... (${mergedBlocks.size}টি অংশ)")

                // Translate all detected blocks in parallel batches via Google Translate GTX
                val translated = GoogleTranslator.translateBlocks(mergedBlocks)
                overlay.setTranslatedBlocks(translated)
            } catch (_: kotlinx.coroutines.CancellationException) {
                // Ignored on manual close or restart
            } catch (_: Exception) {
                activeOverlay?.showMessage("অনুবাদে সমস্যা হয়েছে, ইন্টারনেট চেক করুন")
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

    private fun collectAccessibilityBlocks(service: QuickAccessibilityService): List<TranslationBlock> {
        val results = mutableListOf<TranslationBlock>()
        val seen = mutableSetOf<String>()
        var nextId = 10_000
        try {
            val windows = service.windows ?: emptyList()
            for (window in windows) {
                val root = window.root ?: continue
                if (root.packageName == service.packageName) {
                    continue
                }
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
        out: MutableList<TranslationBlock>,
        seen: MutableSet<String>,
        idProvider: () -> Int
    ) {
        if (!node.isVisibleToUser) return
        val rawText = node.text?.toString()?.trim().orEmpty()
        if (rawText.isNotEmpty() && !isIgnorableText(rawText)) {
            val rect = Rect()
            node.getBoundsInScreen(rect)
            if (rect.width() >= 18 && rect.height() >= 14) {
                val key = "${rect.left / 12}_${rect.top / 12}_$rawText"
                if (seen.add(key)) {
                    out.add(
                        TranslationBlock(
                            id = idProvider(),
                            originalText = rawText.replace(Regex("\\s+"), " "),
                            translatedText = "",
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

    private suspend fun runChineseLatinOcr(bitmap: Bitmap): List<TranslationBlock> =
        suspendCancellableCoroutine { cont ->
            val inputImage = InputImage.fromBitmap(bitmap, 0)
            chineseRecognizer.process(inputImage)
                .addOnSuccessListener { visionText ->
                    val out = mutableListOf<TranslationBlock>()
                    var id = 1
                    for (block in visionText.textBlocks) {
                        for (line in block.lines) {
                            val text = line.text.trim()
                            val box = line.boundingBox ?: continue
                            if (text.isNotEmpty() && !isIgnorableText(text) &&
                                box.width() >= 16 && box.height() >= 12
                            ) {
                                out.add(
                                    TranslationBlock(
                                        id = id++,
                                        originalText = text.replace(Regex("\\s+"), " "),
                                        translatedText = "",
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

    private fun mergeAndFilterBlocks(
        ocrBlocks: List<TranslationBlock>,
        a11yBlocks: List<TranslationBlock>,
        screenWidth: Int,
        screenHeight: Int
    ): List<TranslationBlock> {
        val merged = mutableListOf<TranslationBlock>()
        var nextId = 1

        // Prioritize ML Kit OCR lines because they have crisp visual line bounding boxes
        for (ocr in ocrBlocks) {
            val clamped = clampRect(ocr.bounds, screenWidth, screenHeight)
            if (clamped.width() < 16 || clamped.height() < 12) continue
            if (isPureBangla(ocr.originalText)) continue
            merged.add(ocr.copy(id = nextId++, bounds = clamped))
        }

        // Add Accessibility nodes that don't significantly overlap existing OCR boxes
        for (a11y in a11yBlocks) {
            val clamped = clampRect(a11y.bounds, screenWidth, screenHeight)
            if (clamped.width() < 18 || clamped.height() < 14) continue
            if (isPureBangla(a11y.originalText)) continue
            // Skip gigantic container nodes spanning most of the screen
            if (clamped.height() > screenHeight * 0.45f) continue

            val overlaps = merged.any { existing ->
                computeIoMin(existing.bounds, clamped) > 0.45f
            }
            if (!overlaps) {
                merged.add(a11y.copy(id = nextId++, bounds = clamped))
            }
        }

        // Sort top-to-bottom, left-to-right for predictable UX
        return merged.sortedWith(compareBy({ it.bounds.top / 24 }, { it.bounds.left }))
            .take(65)
    }

    private fun clampRect(rect: Rect, width: Int, height: Int): Rect = Rect(
        rect.left.coerceIn(0, max(0, width - 1)),
        rect.top.coerceIn(0, max(0, height - 1)),
        rect.right.coerceIn(1, max(1, width)),
        rect.bottom.coerceIn(1, max(1, height))
    )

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

    private fun isIgnorableText(text: String): Boolean {
        val trimmed = text.trim()
        if (trimmed.isEmpty()) return true
        // Skip pure punctuation, symbols, and pure digits/times like "12:45" or "88%"
        val hasLetter = trimmed.any { ch ->
            ch.isLetter() || ch.code in 0x4E00..0x9FFF || ch.code in 0x3400..0x4DBF ||
                ch.code in 0x3040..0x30FF || ch.code in 0xAC00..0xD7AF
        }
        if (!hasLetter) return true
        return isPureBangla(trimmed)
    }

    private fun isPureBangla(text: String): Boolean {
        var banglaCount = 0
        var foreignLetterCount = 0
        for (ch in text) {
            when {
                ch.code in 0x0980..0x09FF -> banglaCount++
                ch.isLetter() -> foreignLetterCount++
            }
        }
        return banglaCount > 0 && foreignLetterCount == 0
    }
}
