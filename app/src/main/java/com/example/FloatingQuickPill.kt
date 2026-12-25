package com.example

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import kotlin.math.abs

class FloatingQuickPill(
    private val context: Context,
    private val onTranslateClick: () -> Unit,
    private val onMicClick: () -> Unit
) {
    private val windowManager =
        context.getSystemService(Context.WINDOW_SERVICE) as WindowManager
    private val density = context.resources.displayMetrics.density
    private var pillView: LinearLayout? = null
    private var layoutParams: WindowManager.LayoutParams? = null

    private fun dp(value: Int): Int = (value * density).toInt()
    private fun dpF(value: Float): Float = value * density

    @SuppressLint("ClickableViewAccessibility")
    fun show() {
        if (pillView != null) return

        val screenW = context.resources.displayMetrics.widthPixels
        val screenH = context.resources.displayMetrics.heightPixels
        val onRight = PrefsHelper.isPillOnRight(context)
        val yRatio = PrefsHelper.getPillYRatio(context)

        val container = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(dp(4), dp(6), dp(4), dp(6))
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#E610192D"))
                cornerRadius = dpF(24f)
                setStroke(dp(1), Color.parseColor("#AA00E5C0"))
            }
            elevation = dpF(10f)
        }

        // Top action: 1-tap Screen Translate
        val translateBtn = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            minimumWidth = dp(48)
            minimumHeight = dp(48)
            setPadding(dp(6), dp(6), dp(6), dp(6))
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#FF0A3D3A"))
                cornerRadius = dpF(18f)
            }
        }
        val trIcon = ImageView(context).apply {
            setImageResource(R.drawable.ic_translate)
            setColorFilter(Color.parseColor("#FF00E5C0"))
            layoutParams = LinearLayout.LayoutParams(dp(18), dp(18))
            contentDescription = "অনুবাদ"
        }
        val trLabel = TextView(context).apply {
            text = "অ অনুবাদ"
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 9f)
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            setPadding(0, dp(2), 0, 0)
        }
        translateBtn.addView(trIcon)
        translateBtn.addView(trLabel)
        container.addView(translateBtn)

        val divider = View(context).apply {
            setBackgroundColor(Color.parseColor("#44FFFFFF"))
            layoutParams = LinearLayout.LayoutParams(dp(26), dp(1)).apply {
                topMargin = dp(5)
                bottomMargin = dp(5)
            }
        }
        container.addView(divider)

        // Bottom action: 1-tap Voice Shortcut
        val micBtn = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            minimumWidth = dp(48)
            minimumHeight = dp(48)
            setPadding(dp(6), dp(6), dp(6), dp(6))
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#FF102A49"))
                cornerRadius = dpF(18f)
            }
        }
        val micIcon = ImageView(context).apply {
            setImageResource(R.drawable.ic_mic)
            setColorFilter(Color.parseColor("#FF4DA3FF"))
            layoutParams = LinearLayout.LayoutParams(dp(20), dp(20))
            contentDescription = "ভয়েস কমান্ড"
        }
        micBtn.addView(micIcon)
        container.addView(micBtn)

        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = if (onRight) screenW - dp(62) else dp(4)
            y = (screenH * yRatio).toInt()
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                layoutInDisplayCutoutMode =
                    WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            }
        }

        // Attach shared drag + tap handler on buttons
        var startRawX = 0f
        var startRawY = 0f
        var startX = 0
        var startY = 0
        var isDragging = false

        val makeTouchListener = { onTap: () -> Unit ->
            View.OnTouchListener { _, event ->
                when (event.action) {
                    MotionEvent.ACTION_DOWN -> {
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
                        if (abs(dx) > dp(8) || abs(dy) > dp(8)) {
                            isDragging = true
                        }
                        if (isDragging) {
                            params.x = (startX + dx).coerceIn(0, screenW - dp(56))
                            params.y = (startY + dy).coerceIn(dp(40), screenH - dp(150))
                            try {
                                windowManager.updateViewLayout(container, params)
                            } catch (_: Exception) {
                            }
                        }
                        true
                    }
                    MotionEvent.ACTION_UP -> {
                        if (isDragging) {
                            val centerX = params.x + container.width / 2
                            val snapRight = centerX >= screenW / 2
                            params.x = if (snapRight) screenW - dp(62) else dp(4)
                            try {
                                windowManager.updateViewLayout(container, params)
                            } catch (_: Exception) {
                            }
                            PrefsHelper.savePillPosition(
                                context,
                                params.y.toFloat() / screenH.coerceAtLeast(1),
                                snapRight
                            )
                        } else {
                            onTap()
                        }
                        true
                    }
                    else -> false
                }
            }
        }

        translateBtn.setOnTouchListener(makeTouchListener(onTranslateClick))
        micBtn.setOnTouchListener(makeTouchListener(onMicClick))

        pillView = container
        layoutParams = params
        try {
            windowManager.addView(container, params)
        } catch (_: Exception) {
            pillView = null
            layoutParams = null
        }
    }

    fun hide() {
        val view = pillView ?: return
        pillView = null
        layoutParams = null
        try {
            windowManager.removeView(view)
        } catch (_: Exception) {
        }
    }
}
