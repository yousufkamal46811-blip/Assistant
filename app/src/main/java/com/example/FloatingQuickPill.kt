package com.example

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.FrameLayout
import kotlin.math.abs
import kotlin.math.max

class FloatingQuickPill(
    private val context: Context,
    private val onTranslateClick: () -> Unit
) {
    private val windowManager =
        context.getSystemService(Context.WINDOW_SERVICE) as WindowManager
    private val mainHandler = Handler(Looper.getMainLooper())
    private val density = context.resources.displayMetrics.density

    private var hitBox: FrameLayout? = null
    private var dotView: View? = null
    private var layoutParams: WindowManager.LayoutParams? = null
    private var isOnRightEdge = true

    private val idleFadeRunnable = Runnable { fadeToIdle() }

    private fun dp(value: Int): Int = (value * density).toInt()
    private fun dpF(value: Float): Float = value * density

    @SuppressLint("ClickableViewAccessibility")
    fun show() {
        if (hitBox != null) {
            applyAppearance(revealBriefly = false)
            return
        }

        val screenW = context.resources.displayMetrics.widthPixels
        val screenH = context.resources.displayMetrics.heightPixels
        isOnRightEdge = PrefsHelper.isPillOnRight(context)
        val yRatio = PrefsHelper.getPillYRatio(context)

        val dotSizeDp = PrefsHelper.getDotSizeDp(context)
        val hitSizeDp = max(dotSizeDp + 10, 24)

        val container = FrameLayout(context).apply {
            clipChildren = false
            clipToPadding = false
            contentDescription = "স্ক্রিন ট্রান্সলেট বিন্দু"
        }

        val circle = View(context).apply {
            background = createDotDrawable()
            layoutParams = FrameLayout.LayoutParams(
                dp(dotSizeDp),
                dp(dotSizeDp),
                Gravity.CENTER
            )
        }
        dotView = circle
        container.addView(circle)

        val params = WindowManager.LayoutParams(
            dp(hitSizeDp),
            dp(hitSizeDp),
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = if (isOnRightEdge) screenW - dp(hitSizeDp) else 0
            y = (screenH * yRatio).toInt().coerceIn(dp(40), screenH - dp(hitSizeDp + 60))
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                layoutInDisplayCutoutMode =
                    WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            }
        }

        var startRawX = 0f
        var startRawY = 0f
        var startX = 0
        var startY = 0
        var isDragging = false

        container.setOnTouchListener { _, event ->
            val currentScreenW = context.resources.displayMetrics.widthPixels
            val currentScreenH = context.resources.displayMetrics.heightPixels
            val currentHitW = params.width

            when (event.action) {
                MotionEvent.ACTION_DOWN -> {
                    mainHandler.removeCallbacks(idleFadeRunnable)
                    dotView?.animate()?.cancel()
                    dotView?.animate()
                        ?.alpha(0.95f)
                        ?.translationX(0f)
                        ?.setDuration(120L)
                        ?.start()
                    startRawX = event.rawX
                    startRawY = event.rawY
                    startX = params.x
                    startY = params.y
                    isDragging = false
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = (event.rawX - startRawX).toInt()
                    val dy = (event.rawY - startRawY).toInt()
                    if (abs(dx) > dp(6) || abs(dy) > dp(6)) {
                        isDragging = true
                    }
                    if (isDragging) {
                        params.x = (startX + dx).coerceIn(0, max(0, currentScreenW - currentHitW))
                        params.y = (startY + dy).coerceIn(dp(36), max(dp(36), currentScreenH - currentHitW - dp(48)))
                        try {
                            windowManager.updateViewLayout(container, params)
                        } catch (_: Exception) {
                        }
                    }
                    true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    if (isDragging) {
                        val centerX = params.x + currentHitW / 2
                        isOnRightEdge = centerX >= currentScreenW / 2
                        params.x = if (isOnRightEdge) max(0, currentScreenW - currentHitW) else 0
                        try {
                            windowManager.updateViewLayout(container, params)
                        } catch (_: Exception) {
                        }
                        PrefsHelper.savePillPosition(
                            context,
                            params.y.toFloat() / currentScreenH.coerceAtLeast(1),
                            isOnRightEdge
                        )
                        scheduleIdleFade()
                    } else if (event.action == MotionEvent.ACTION_UP) {
                        onTranslateClick()
                    } else {
                        scheduleIdleFade()
                    }
                    true
                }
                else -> false
            }
        }

        hitBox = container
        layoutParams = params
        try {
            windowManager.addView(container, params)
            scheduleIdleFade()
        } catch (_: Exception) {
            hitBox = null
            dotView = null
            layoutParams = null
        }
    }

    fun applyAppearance(revealBriefly: Boolean) {
        val container = hitBox ?: return
        val circle = dotView ?: return
        val params = layoutParams ?: return

        val dotSizeDp = PrefsHelper.getDotSizeDp(context)
        val hitSizeDp = max(dotSizeDp + 10, 24)
        val idleOpacity = PrefsHelper.getDotOpacity(context)

        val screenW = context.resources.displayMetrics.widthPixels
        params.width = dp(hitSizeDp)
        params.height = dp(hitSizeDp)
        params.x = if (isOnRightEdge) max(0, screenW - params.width) else 0

        circle.background = createDotDrawable()
        circle.layoutParams = FrameLayout.LayoutParams(
            dp(dotSizeDp),
            dp(dotSizeDp),
            Gravity.CENTER
        )

        try {
            windowManager.updateViewLayout(container, params)
        } catch (_: Exception) {
        }

        mainHandler.removeCallbacks(idleFadeRunnable)
        circle.animate().cancel()
        if (revealBriefly) {
            circle.alpha = max(idleOpacity, 0.72f)
            circle.translationX = 0f
            scheduleIdleFade()
        } else {
            circle.alpha = idleOpacity
            circle.translationX = getTuckOffsetPx()
        }
    }

    private fun scheduleIdleFade() {
        mainHandler.removeCallbacks(idleFadeRunnable)
        mainHandler.postDelayed(idleFadeRunnable, 2000L)
    }

    private fun fadeToIdle() {
        val circle = dotView ?: return
        val targetAlpha = PrefsHelper.getDotOpacity(context)
        circle.animate().cancel()
        circle.animate()
            .alpha(targetAlpha)
            .translationX(getTuckOffsetPx())
            .setDuration(260L)
            .start()
    }

    private fun getTuckOffsetPx(): Float {
        // Tuck 3dp subtly toward the anchored edge when idle
        return if (isOnRightEdge) dpF(3f) else -dpF(3f)
    }

    private fun createDotDrawable(): GradientDrawable = GradientDrawable().apply {
        shape = GradientDrawable.OVAL
        setColor(Color.parseColor("#E67FFFE8"))
        setStroke(dpF(1.2f).toInt().coerceAtLeast(1), Color.parseColor("#F0FFFFFF"))
    }

    fun hide() {
        mainHandler.removeCallbacks(idleFadeRunnable)
        dotView?.animate()?.cancel()
        val view = hitBox ?: return
        hitBox = null
        dotView = null
        layoutParams = null
        try {
            windowManager.removeView(view)
        } catch (_: Exception) {
        }
    }
}
