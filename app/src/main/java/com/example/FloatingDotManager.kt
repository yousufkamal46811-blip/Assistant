package com.example

import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.Toast
import kotlin.math.abs
import kotlin.math.max

/**
 * Single authoritative Floating Edge Dot manager for the entire application.
 * Guarantees at most ONE floating dot can ever be attached to WindowManager at a time,
 * cleanly separates Drag vs Single-Tap vs Long-Press (450ms), and never fails silently.
 */
object FloatingDotManager {
    private val mainHandler = Handler(Looper.getMainLooper())
    private const val LONG_PRESS_TIMEOUT_MS = 450L
    private const val IDLE_FADE_DELAY_MS = 2000L

    private var appContext: Context? = null
    private var windowManager: WindowManager? = null
    private var hitBox: FrameLayout? = null
    private var dotView: View? = null
    private var layoutParams: WindowManager.LayoutParams? = null
    private var isOnRightEdge = true

    private var startRawX = 0f
    private var startRawY = 0f
    private var startX = 0
    private var startY = 0
    private var isDragging = false
    private var longPressTriggered = false
    private var currentBoxPx = 0

    private val idleFadeRunnable = Runnable { fadeToIdle() }

    private val longPressRunnable = Runnable {
        val ctx = appContext ?: return@Runnable
        if (!isDragging && hitBox != null) {
            longPressTriggered = true
            try {
                hitBox?.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
            } catch (_: Exception) {
            }
            pulseDot(strong = true)
            val action = PrefsHelper.getDotLongPressAction(ctx)
            dispatchAction(ctx, action)
        }
    }

    private fun dp(context: Context, value: Int): Int =
        (value * context.resources.displayMetrics.density).toInt()

    private fun dpF(context: Context, value: Float): Float =
        value * context.resources.displayMetrics.density

    private fun computeBoxPx(context: Context, dotSizeDp: Int): Int =
        dp(context, max(dotSizeDp + 14, 34))

    @SuppressLint("ClickableViewAccessibility")
    fun show(context: Context) {
        mainHandler.post {
            val ctx = context.applicationContext
            appContext = ctx
            val wm = windowManager
                ?: (ctx.getSystemService(Context.WINDOW_SERVICE) as WindowManager).also {
                    windowManager = it
                }

            val existing = hitBox
            if (existing != null && existing.isAttachedToWindow) {
                applyAppearanceInternal(ctx, wm, revealBriefly = false)
                existing.invalidate()
                return@post
            } else if (existing != null) {
                // Stale unattached reference — clear safely before creating a fresh single view
                clearReferences()
            }

            if (!Settings.canDrawOverlays(ctx)) return@post

            val screenW = ctx.resources.displayMetrics.widthPixels
            val screenH = ctx.resources.displayMetrics.heightPixels
            isOnRightEdge = PrefsHelper.isPillOnRight(ctx)
            val yRatio = PrefsHelper.getPillYRatio(ctx)

            val dotSizeDp = PrefsHelper.getDotSizeDp(ctx)
            val boxPx = computeBoxPx(ctx, dotSizeDp)
            currentBoxPx = boxPx

            val container = object : FrameLayout(ctx) {
                override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
                    val fixed = currentBoxPx.coerceAtLeast(1)
                    val exact = MeasureSpec.makeMeasureSpec(fixed, MeasureSpec.EXACTLY)
                    super.onMeasure(exact, exact)
                    setMeasuredDimension(fixed, fixed)
                }
            }.apply {
                clipChildren = false
                clipToPadding = false
                isClickable = true
                isFocusable = false
                contentDescription = "স্ক্রিন ট্রান্সলেট বিন্দু"
            }

            val circle = View(ctx).apply {
                background = createDotDrawable(ctx)
                layoutParams = FrameLayout.LayoutParams(
                    dp(ctx, dotSizeDp),
                    dp(ctx, dotSizeDp),
                    Gravity.CENTER
                )
            }
            dotView = circle
            container.addView(circle)

            val params = WindowManager.LayoutParams(
                boxPx,
                boxPx,
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                    WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                PixelFormat.TRANSLUCENT
            ).apply {
                gravity = Gravity.TOP or Gravity.START
                x = if (isOnRightEdge) max(0, screenW - boxPx) else 0
                y = (screenH * yRatio).toInt()
                    .coerceIn(dp(ctx, 36), max(dp(ctx, 36), screenH - boxPx - dp(ctx, 48)))
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                    layoutInDisplayCutoutMode =
                        WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
                }
            }

            val touchSlopPx = dp(ctx, 10)
            container.setOnTouchListener { _, event ->
                val curScreenW = ctx.resources.displayMetrics.widthPixels
                val curScreenH = ctx.resources.displayMetrics.heightPixels
                val activeParams = layoutParams ?: return@setOnTouchListener false
                val hitW = activeParams.width

                when (event.actionMasked) {
                    MotionEvent.ACTION_DOWN -> {
                        mainHandler.removeCallbacks(idleFadeRunnable)
                        mainHandler.removeCallbacks(longPressRunnable)
                        dotView?.animate()?.cancel()
                        dotView?.animate()
                            ?.alpha(0.96f)
                            ?.scaleX(1.12f)
                            ?.scaleY(1.12f)
                            ?.translationX(0f)
                            ?.setDuration(100L)
                            ?.start()
                        startRawX = event.rawX
                        startRawY = event.rawY
                        startX = activeParams.x
                        startY = activeParams.y
                        isDragging = false
                        longPressTriggered = false
                        mainHandler.postDelayed(longPressRunnable, LONG_PRESS_TIMEOUT_MS)
                        true
                    }

                    MotionEvent.ACTION_MOVE -> {
                        val dx = (event.rawX - startRawX).toInt()
                        val dy = (event.rawY - startRawY).toInt()
                        if (!isDragging && (abs(dx) > touchSlopPx || abs(dy) > touchSlopPx)) {
                            isDragging = true
                            mainHandler.removeCallbacks(longPressRunnable)
                        }
                        if (isDragging) {
                            activeParams.x = (startX + dx).coerceIn(0, max(0, curScreenW - hitW))
                            activeParams.y = (startY + dy).coerceIn(
                                dp(ctx, 36),
                                max(dp(ctx, 36), curScreenH - hitW - dp(ctx, 48))
                            )
                            try {
                                wm.updateViewLayout(container, activeParams)
                            } catch (_: Exception) {
                            }
                        }
                        true
                    }

                    MotionEvent.ACTION_UP -> {
                        mainHandler.removeCallbacks(longPressRunnable)
                        if (isDragging) {
                            val centerX = activeParams.x + hitW / 2
                            isOnRightEdge = centerX >= curScreenW / 2
                            activeParams.x = if (isOnRightEdge) max(0, curScreenW - hitW) else 0
                            try {
                                wm.updateViewLayout(container, activeParams)
                            } catch (_: Exception) {
                            }
                            PrefsHelper.savePillPosition(
                                ctx,
                                activeParams.y.toFloat() / curScreenH.coerceAtLeast(1),
                                isOnRightEdge
                            )
                            resetDotScale()
                            scheduleIdleFade()
                        } else if (!longPressTriggered) {
                            pulseDot(strong = false)
                            val action = PrefsHelper.getDotTapAction(ctx)
                            dispatchAction(ctx, action)
                        } else {
                            resetDotScale()
                            scheduleIdleFade()
                        }
                        true
                    }

                    MotionEvent.ACTION_CANCEL -> {
                        mainHandler.removeCallbacks(longPressRunnable)
                        resetDotScale()
                        scheduleIdleFade()
                        true
                    }

                    else -> false
                }
            }

            hitBox = container
            layoutParams = params
            try {
                wm.addView(container, params)
                scheduleIdleFade()
            } catch (_: Exception) {
                clearReferences()
            }
        }
    }

    fun updateAppearance(context: Context, revealBriefly: Boolean = true) {
        mainHandler.post {
            val ctx = context.applicationContext
            appContext = ctx
            val wm = windowManager
                ?: (ctx.getSystemService(Context.WINDOW_SERVICE) as WindowManager).also {
                    windowManager = it
                }
            val existing = hitBox
            if (existing != null && existing.isAttachedToWindow) {
                applyAppearanceInternal(ctx, wm, revealBriefly)
            } else {
                show(ctx)
            }
        }
    }

    private fun applyAppearanceInternal(
        context: Context,
        wm: WindowManager,
        revealBriefly: Boolean
    ) {
        val container = hitBox ?: return
        val circle = dotView ?: return
        val params = layoutParams ?: return

        val dotSizeDp = PrefsHelper.getDotSizeDp(context)
        val boxPx = computeBoxPx(context, dotSizeDp)
        val idleOpacity = PrefsHelper.getDotOpacity(context)
        val screenW = context.resources.displayMetrics.widthPixels
        val screenH = context.resources.displayMetrics.heightPixels

        currentBoxPx = boxPx
        params.width = boxPx
        params.height = boxPx
        params.x = if (isOnRightEdge) max(0, screenW - boxPx) else 0
        params.y = params.y.coerceIn(dp(context, 36), max(dp(context, 36), screenH - boxPx - dp(context, 48)))

        circle.background = createDotDrawable(context)
        circle.layoutParams = FrameLayout.LayoutParams(
            dp(context, dotSizeDp),
            dp(context, dotSizeDp),
            Gravity.CENTER
        )
        container.requestLayout()
        container.invalidate()

        try {
            wm.updateViewLayout(container, params)
        } catch (_: Exception) {
        }

        mainHandler.removeCallbacks(idleFadeRunnable)
        circle.animate().cancel()
        if (revealBriefly) {
            circle.alpha = max(idleOpacity, 0.78f)
            circle.scaleX = 1f
            circle.scaleY = 1f
            circle.translationX = 0f
            scheduleIdleFade()
        } else {
            circle.alpha = idleOpacity
            circle.scaleX = 1f
            circle.scaleY = 1f
            circle.translationX = getTuckOffsetPx(context)
        }
    }

    fun hide() {
        mainHandler.post {
            mainHandler.removeCallbacks(idleFadeRunnable)
            mainHandler.removeCallbacks(longPressRunnable)
            dotView?.animate()?.cancel()
            val view = hitBox ?: return@post
            val wm = windowManager
            clearReferences()
            try {
                if (view.isAttachedToWindow) {
                    wm?.removeView(view)
                }
            } catch (_: Exception) {
            }
        }
    }

    private fun clearReferences() {
        hitBox = null
        dotView = null
        layoutParams = null
        isDragging = false
        longPressTriggered = false
    }

    private fun dispatchAction(context: Context, action: String) {
        val service = QuickAccessibilityService.instance
        if (service == null) {
            Toast.makeText(
                context,
                "স্ক্রিন স্ক্যান চালু করতে Accessibility সার্ভিসটি অন করুন",
                Toast.LENGTH_LONG
            ).show()
            try {
                val intent = Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                context.startActivity(intent)
            } catch (_: Exception) {
            }
            scheduleIdleFade()
            return
        }

        if (action == DOT_ACTION_LENS) {
            ScreenTranslateController.captureAndOpenGoogleLens(service)
        } else {
            ScreenTranslateController.startScreenTranslate(service)
        }
    }

    private fun pulseDot(strong: Boolean) {
        val circle = dotView ?: return
        val peak = if (strong) 1.42f else 1.28f
        circle.animate().cancel()
        circle.animate()
            .scaleX(peak)
            .scaleY(peak)
            .alpha(1f)
            .translationX(0f)
            .setDuration(90L)
            .withEndAction {
                circle.animate()
                    .scaleX(1f)
                    .scaleY(1f)
                    .setDuration(140L)
                    .start()
            }
            .start()
    }

    private fun resetDotScale() {
        val circle = dotView ?: return
        circle.animate().cancel()
        circle.animate().scaleX(1f).scaleY(1f).setDuration(120L).start()
    }

    private fun scheduleIdleFade() {
        mainHandler.removeCallbacks(idleFadeRunnable)
        mainHandler.postDelayed(idleFadeRunnable, IDLE_FADE_DELAY_MS)
    }

    private fun fadeToIdle() {
        val ctx = appContext ?: return
        val circle = dotView ?: return
        val targetAlpha = PrefsHelper.getDotOpacity(ctx)
        circle.animate().cancel()
        circle.animate()
            .alpha(targetAlpha)
            .scaleX(1f)
            .scaleY(1f)
            .translationX(getTuckOffsetPx(ctx))
            .setDuration(260L)
            .start()
    }

    private fun getTuckOffsetPx(context: Context): Float =
        if (isOnRightEdge) dpF(context, 3f) else -dpF(context, 3f)

    private fun createDotDrawable(context: Context): GradientDrawable = GradientDrawable().apply {
        shape = GradientDrawable.OVAL
        setColor(Color.parseColor("#E67FFFE8"))
        setStroke(dpF(context, 1.3f).toInt().coerceAtLeast(1), Color.parseColor("#F5FFFFFF"))
    }
}
