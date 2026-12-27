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
        val density = service.resources.displayMetrics.density
        val statusBarHeight = getSystemDimen(service, "status_bar_height", (28 * density).toInt())
        val navBarHeight = getSystemDimen(service, "navigation_bar_height", (24 * density).toInt())
        val statusBarCutoffY = max(statusBarHeight + (8 * density).toInt(), (40 * density).toInt())

        activeJob = scope.launch {
            try {
                // Hide tiny Edge Dot for 90ms so it never appears inside the screenshot
                service.setEdgeDotTemporarilyHidden(true)
                if (extraDelayMs > 0L) {
                    delay(extraDelayMs)
                }
                delay(90L)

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

                val navBarCutoffY = bitmap.height - navBarHeight

                // Capture clean Accessibility nodes right alongside the screenshot
                val accessibilityBlocks = ScreenTextExtractor.collectAccessibilityBlocks(
                    service = service,
                    screenWidth = bitmap.width,
                    screenHeight = bitmap.height,
                    statusBarCutoffY = statusBarCutoffY,
                    navBarCutoffY = navBarCutoffY
                )

                // Immediately show frozen screenshot overlay with top language switcher
                val overlay = ScreenTranslateOverlayView(
                    context = service,
                    screenshot = bitmap,
                    initialTargetLang = targetLang,
                    onDismissRequest = { dismissOverlay() }
                )
                activeOverlay = overlay
                overlay.show()

                // Run ML Kit Chinese + Latin OCR on the software ARGB_8888 Bitmap
                val rawOcrLines = withContext(Dispatchers.Default) {
                    runChineseLatinOcr(bitmap)
                }

                // Reconcile into strict single-layer blocks + pre-sample local background & ink colors
                val cleanBlocks = withContext(Dispatchers.Default) {
                    ScreenTextExtractor.reconcileAndStyleBlocks(
                        bitmap = bitmap,
                        rawOcrLines = rawOcrLines,
                        a11yBlocks = accessibilityBlocks,
                        statusBarCutoffY = statusBarCutoffY,
                        navBarCutoffY = navBarCutoffY,
                        density = density
                    )
                }

                if (cleanBlocks.isEmpty()) {
                    overlay.showStatusMessage(
                        if (targetLang == LANG_ENGLISH) "No translatable text found"
                        else "অনুবাদযোগ্য লেখা পাওয়া যায়নি",
                        autoHideMs = 2000L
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

    private suspend fun runChineseLatinOcr(bitmap: Bitmap): List<ScreenTextExtractor.RawOcrLine> =
        suspendCancellableCoroutine { cont ->
            val inputImage = InputImage.fromBitmap(bitmap, 0)
            chineseRecognizer.process(inputImage)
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
        }

    private fun getSystemDimen(context: Context, name: String, fallbackPx: Int): Int {
        val resId = context.resources.getIdentifier(name, "dimen", "android")
        return if (resId > 0) context.resources.getDimensionPixelSize(resId) else fallbackPx
    }
}
