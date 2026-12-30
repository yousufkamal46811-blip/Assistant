package com.example

import android.accessibilityservice.AccessibilityService
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Rect
import android.hardware.HardwareBuffer
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.view.Display
import android.widget.Toast
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.TextRecognizer
import com.google.mlkit.vision.text.chinese.ChineseTextRecognizerOptions
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import kotlinx.coroutines.CancellationException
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
import kotlin.math.roundToInt

object ScreenTranslateController {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val mainHandler = Handler(Looper.getMainLooper())
    private var activeJob: Job? = null
    private var activeOverlay: ScreenTranslateOverlayView? = null

    @Volatile
    private var isCapturing: Boolean = false
    private val captureGuardResetRunnable = Runnable { isCapturing = false }

    // Lazy ML Kit initialization safely wrapped in runCatching so service never crashes
    private val chineseRecognizer: TextRecognizer? by lazy {
        runCatching {
            TextRecognition.getClient(ChineseTextRecognizerOptions.Builder().build())
        }.getOrNull()
    }

    private val latinRecognizer: TextRecognizer? by lazy {
        runCatching {
            TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS)
        }.getOrNull()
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

    private fun acquireCaptureGuard(): Boolean {
        if (isCapturing) return false
        isCapturing = true
        mainHandler.removeCallbacks(captureGuardResetRunnable)
        // Automatic 2000ms fail-safe reset so the dot can NEVER get permanently locked
        mainHandler.postDelayed(captureGuardResetRunnable, 2000L)
        return true
    }

    private fun releaseCaptureGuard() {
        mainHandler.removeCallbacks(captureGuardResetRunnable)
        isCapturing = false
    }

    private fun requireReadyService(context: Context): QuickAccessibilityService? {
        val appContext = context.applicationContext
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) {
            showToast(appContext, "স্ক্রিন ট্রান্সলেটের জন্য Android 11 বা নতুন ভার্সন প্রয়োজন")
            return null
        }

        val service = QuickAccessibilityService.instance
        if (service == null) {
            showToast(appContext, "স্ক্রিন স্ক্যান চালু করতে Accessibility সার্ভিসটি অন করুন")
            try {
                val intent = Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                appContext.startActivity(intent)
            } catch (_: Exception) {
            }
            return null
        }
        return service
    }

    fun captureAndOpenGoogleLens(context: Context, extraDelayMs: Long = 0L) {
        val appContext = context.applicationContext
        val service = requireReadyService(appContext) ?: return
        if (!acquireCaptureGuard()) return

        activeJob?.cancel()
        activeJob = scope.launch {
            try {
                service.setEdgeDotTemporarilyHidden(true)
                if (extraDelayMs > 0L) delay(extraDelayMs)
                delay(90L)

                val result = captureScreenBitmap(service)
                val bitmap = result.bitmap
                if (bitmap == null) {
                    showCaptureErrorToast(appContext, result.errorCode)
                    return@launch
                }
                try {
                    GoogleLensBridge.openInGoogleLensAsync(service, bitmap)
                } finally {
                    if (!bitmap.isRecycled) bitmap.recycle()
                }
            } catch (_: CancellationException) {
                // Superseded
            } catch (_: Exception) {
                showToast(appContext, "Google Lens-এ খোলা যায়নি, আবার চেষ্টা করুন")
            } finally {
                releaseCaptureGuard()
                service.restoreEdgeDotIfEnabled()
            }
        }
    }

    fun startScreenTranslate(context: Context, extraDelayMs: Long = 0L) {
        val appContext = context.applicationContext
        val service = requireReadyService(appContext) ?: return

        if (!Settings.canDrawOverlays(appContext)) {
            showToast(appContext, "প্রথমে স্ক্রিন ওভারলে পারমিশন দিন")
            return
        }

        if (!acquireCaptureGuard()) return

        activeJob?.cancel()
        activeOverlay?.dismiss()
        activeOverlay = null

        val targetLang = PrefsHelper.getDefaultTargetLang(appContext)
        val density = service.resources.displayMetrics.density
        val statusBarHeight = getSystemDimen(service, "status_bar_height", (28 * density).toInt())
        val navBarHeight = getSystemDimen(service, "navigation_bar_height", (24 * density).toInt())
        val statusBarCutoffY = max(statusBarHeight + (8 * density).toInt(), (40 * density).toInt())

        activeJob = scope.launch {
            var captureSucceeded = false
            try {
                // Hide tiny Edge Dot for 90ms so it never appears inside the screenshot
                service.setEdgeDotTemporarilyHidden(true)
                if (extraDelayMs > 0L) delay(extraDelayMs)
                delay(90L)

                val captureResult = captureScreenBitmap(service)
                val bitmap = captureResult.bitmap
                if (bitmap == null) {
                    showCaptureErrorToast(appContext, captureResult.errorCode)
                    return@launch
                }
                captureSucceeded = true

                val navBarCutoffY = bitmap.height - navBarHeight

                // Capture clean Accessibility nodes right alongside the screenshot
                val accessibilityBlocks = ScreenTextExtractor.collectAccessibilityBlocks(
                    service = service,
                    screenWidth = bitmap.width,
                    screenHeight = bitmap.height,
                    statusBarCutoffY = statusBarCutoffY,
                    navBarCutoffY = navBarCutoffY
                )

                // Immediately show frozen screenshot overlay with compact language & Lens pill
                val overlay = ScreenTranslateOverlayView(
                    context = service,
                    screenshot = bitmap,
                    initialTargetLang = targetLang,
                    statusBarCutoffY = statusBarCutoffY,
                    navBarCutoffY = navBarCutoffY,
                    onDismissRequest = { dismissOverlay() }
                )
                activeOverlay = overlay
                overlay.show()
                releaseCaptureGuard()

                // Pass 1 + Pass 2 Dual-Engine OCR + Contrast-Boosted Grayscale Recovery
                val mergedOcrLines = withContext(Dispatchers.Default) {
                    val pass1 = runDualEngineOcr(bitmap)
                    val contrastBmp = try {
                        ImageEnhanceHelper.createContrastGrayscale(bitmap)
                    } catch (_: OutOfMemoryError) {
                        null
                    }
                    val pass2 = if (contrastBmp != null) {
                        try {
                            runDualEngineOcr(contrastBmp)
                        } finally {
                            if (!contrastBmp.isRecycled) contrastBmp.recycle()
                        }
                    } else {
                        emptyList()
                    }
                    ScreenTextExtractor.mergeOcrLinesByIoU(pass1, pass2, iouThreshold = 0.25f)
                }

                // Reconcile into strict single-layer blocks + pre-sample local background & ink colors
                val cleanBlocks = withContext(Dispatchers.Default) {
                    ScreenTextExtractor.reconcileAndStyleBlocks(
                        bitmap = bitmap,
                        rawOcrLines = mergedOcrLines,
                        a11yBlocks = accessibilityBlocks,
                        statusBarCutoffY = statusBarCutoffY,
                        navBarCutoffY = navBarCutoffY,
                        density = density
                    )
                }

                if (cleanBlocks.isEmpty()) {
                    overlay.showStatusMessage(
                        if (targetLang == LANG_ENGLISH) "No text found — zoom & tap ঘোলা স্ক্যান"
                        else "লেখা পাওয়া যায়নি — জুম করে ঘোলা স্ক্যান চাপুন",
                        autoHideMs = 2400L
                    )
                    overlay.onLanguageTranslationFinished(targetLang)
                    return@launch
                }

                overlay.setDetectedBlocks(cleanBlocks)
                overlay.showStatusMessage(
                    if (targetLang == LANG_ENGLISH) "Translating to English..."
                    else "বাংলায় অনুবাদ করা হচ্ছে..."
                )

                GoogleTranslateClient.translateBlocks(cleanBlocks, targetLang)
                overlay.onLanguageTranslationFinished(targetLang)
            } catch (_: CancellationException) {
                // Closed by user or superseded by new capture
            } catch (_: Exception) {
                activeOverlay?.showStatusMessage("অনুবাদে সমস্যা হয়েছে, ইন্টারনেট চেক করুন")
            } finally {
                releaseCaptureGuard()
                if (!captureSucceeded) {
                    service.restoreEdgeDotIfEnabled()
                }
            }
        }
    }

    /**
     * Zoomed Region 2x Super-Scan:
     * Crops the zoomed viewport from the original full-res screenshot, upscales 2.0x (max 2600px),
     * applies contrast stretch + 3x3 unsharp-mask sharpening, runs dual-engine ML Kit OCR,
     * maps newly recovered text/phone numbers back to full-screen coordinates, translates them,
     * and returns the sharpened crop bitmap for instant Google Lens handoff.
     */
    suspend fun superScanZoomedRegion(
        sourceScreenshot: Bitmap,
        cropRectInBitmap: Rect,
        existingBlocks: List<DetectedTextBlock>,
        statusBarCutoffY: Int,
        navBarCutoffY: Int,
        density: Float,
        targetLang: String
    ): Pair<Bitmap?, List<DetectedTextBlock>> = withContext(Dispatchers.Default) {
        if (sourceScreenshot.isRecycled) return@withContext (null to emptyList())
        val cropLeft = cropRectInBitmap.left.coerceIn(0, sourceScreenshot.width - 2)
        val cropTop = cropRectInBitmap.top.coerceIn(0, sourceScreenshot.height - 2)
        val cropRight = cropRectInBitmap.right.coerceIn(cropLeft + 2, sourceScreenshot.width)
        val cropBottom = cropRectInBitmap.bottom.coerceIn(cropTop + 2, sourceScreenshot.height)
        val safeCropRect = Rect(cropLeft, cropTop, cropRight, cropBottom)

        val sharpened = ImageEnhanceHelper.createSharpenedZoomCrop(sourceScreenshot, safeCropRect)
            ?: return@withContext (null to emptyList())

        val cropOcrLines = runDualEngineOcr(sharpened)
        val scaleBackX = safeCropRect.width().toFloat() / max(1, sharpened.width).toFloat()
        val scaleBackY = safeCropRect.height().toFloat() / max(1, sharpened.height).toFloat()

        val mappedLines = cropOcrLines.map { line ->
            val mappedRect = Rect(
                (cropLeft + line.bounds.left * scaleBackX).roundToInt(),
                (cropTop + line.bounds.top * scaleBackY).roundToInt(),
                (cropLeft + line.bounds.right * scaleBackX).roundToInt(),
                (cropTop + line.bounds.bottom * scaleBackY).roundToInt()
            )
            ScreenTextExtractor.RawOcrLine(line.text, mappedRect)
        }

        val recoveredBlocks = ScreenTextExtractor.buildRecoveredBlocks(
            fullScreenshot = sourceScreenshot,
            recoveredOcrLines = mappedLines,
            existingBlocks = existingBlocks,
            statusBarCutoffY = statusBarCutoffY,
            navBarCutoffY = navBarCutoffY,
            density = density
        )

        if (recoveredBlocks.isNotEmpty() && targetLang != LANG_ORIGINAL) {
            GoogleTranslateClient.translateBlocks(recoveredBlocks, targetLang)
        }
        sharpened to recoveredBlocks
    }

    private suspend fun runDualEngineOcr(bitmap: Bitmap): List<ScreenTextExtractor.RawOcrLine> {
        val cnLines = chineseRecognizer?.let { runRecognizer(it, bitmap) }.orEmpty()
        val enLines = latinRecognizer?.let { runRecognizer(it, bitmap) }.orEmpty()
        return ScreenTextExtractor.mergeOcrLinesByIoU(cnLines, enLines, iouThreshold = 0.25f)
    }

    private suspend fun runRecognizer(
        recognizer: TextRecognizer,
        bitmap: Bitmap
    ): List<ScreenTextExtractor.RawOcrLine> = suspendCancellableCoroutine { cont ->
        if (bitmap.isRecycled) {
            if (cont.isActive) cont.resume(emptyList())
            return@suspendCancellableCoroutine
        }
        try {
            val inputImage = InputImage.fromBitmap(bitmap, 0)
            recognizer.process(inputImage)
                .addOnSuccessListener { visionText ->
                    val out = mutableListOf<ScreenTextExtractor.RawOcrLine>()
                    for (block in visionText.textBlocks) {
                        for (line in block.lines) {
                            val text = line.text.trim()
                            val box = line.boundingBox ?: continue
                            if (text.isNotEmpty()) {
                                out.add(ScreenTextExtractor.RawOcrLine(text, Rect(box)))
                            }
                        }
                    }
                    if (cont.isActive) cont.resume(out)
                }
                .addOnFailureListener {
                    if (cont.isActive) cont.resume(emptyList())
                }
        } catch (_: Exception) {
            if (cont.isActive) cont.resume(emptyList())
        }
    }

    private data class CaptureResult(val bitmap: Bitmap?, val errorCode: Int = 0)

    private suspend fun captureScreenBitmap(service: QuickAccessibilityService): CaptureResult =
        suspendCancellableCoroutine { cont ->
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) {
                if (cont.isActive) cont.resume(CaptureResult(null, -1))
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
                            if (cont.isActive) cont.resume(CaptureResult(softwareBitmap, 0))
                        }

                        override fun onFailure(errorCode: Int) {
                            if (cont.isActive) cont.resume(CaptureResult(null, errorCode))
                        }
                    }
                )
            } catch (_: Exception) {
                if (cont.isActive) cont.resume(CaptureResult(null, -1))
            }
        }

    private fun showCaptureErrorToast(context: Context, errorCode: Int) {
        val msg = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R &&
            errorCode == AccessibilityService.ERROR_TAKE_SCREENSHOT_INTERVAL_TIME_SHORT
        ) {
            "১ সেকেন্ড অপেক্ষা করে আবার টিপুন"
        } else {
            "স্ক্রিনশট নেওয়া যায়নি, আবার চেষ্টা করুন"
        }
        showToast(context, msg)
    }

    private fun showToast(context: Context, message: String) {
        mainHandler.post {
            Toast.makeText(context, message, Toast.LENGTH_LONG).show()
        }
    }

    private fun getSystemDimen(context: Context, name: String, fallbackPx: Int): Int {
        val resId = context.resources.getIdentifier(name, "dimen", "android")
        return if (resId > 0) context.resources.getDimensionPixelSize(resId) else fallbackPx
    }
}
