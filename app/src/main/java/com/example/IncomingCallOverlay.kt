package com.example

import android.content.Context
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.util.TypedValue
import android.view.Gravity
import android.view.WindowManager
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView

class IncomingCallOverlay(
    private val context: Context,
    private val onAnswerClick: () -> Unit,
    private val onRejectClick: () -> Unit
) {
    private val windowManager =
        context.getSystemService(Context.WINDOW_SERVICE) as WindowManager
    private val mainHandler = Handler(Looper.getMainLooper())
    private val density = context.resources.displayMetrics.density

    private var rootView: LinearLayout? = null
    private var statusText: TextView? = null

    private fun dp(value: Int): Int = (value * density).toInt()
    private fun dpF(value: Float): Float = value * density

    fun show() {
        if (rootView != null) return

        val container = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(14), dp(16), dp(14))
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#F20F172A"))
                cornerRadius = dpF(22f)
                setStroke(dp(1), Color.parseColor("#CC00E5C0"))
            }
            elevation = dpF(16f)
        }

        val title = TextView(context).apply {
            text = "কল আসছে — ভয়েস অ্যাসিস্ট চালু"
            setTextColor(Color.parseColor("#FF00E5C0"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            gravity = Gravity.CENTER
        }
        container.addView(title)

        val status = TextView(context).apply {
            text = "বলুন: \"কল ধরো\" বা \"কল কাটো\""
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            gravity = Gravity.CENTER
            setPadding(0, dp(4), 0, dp(12))
        }
        statusText = status
        container.addView(status)

        val btnRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
        }

        val rejectBtn = createCallButton(
            label = "কেটে দিন",
            iconRes = R.drawable.ic_call_end,
            bgHex = "#FFE11D48",
            onClick = onRejectClick
        )
        btnRow.addView(rejectBtn)

        val gap = LinearLayout(context).apply {
            layoutParams = LinearLayout.LayoutParams(dp(12), 1)
        }
        btnRow.addView(gap)

        val answerBtn = createCallButton(
            label = "কল ধরুন",
            iconRes = R.drawable.ic_call,
            bgHex = "#FF059669",
            onClick = onAnswerClick
        )
        btnRow.addView(answerBtn)

        container.addView(btnRow)

        @Suppress("DEPRECATION")
        val params = WindowManager.LayoutParams(
            context.resources.displayMetrics.widthPixels - dp(28),
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON or
                WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
            y = dp(90)
        }

        rootView = container
        try {
            windowManager.addView(container, params)
        } catch (_: Exception) {
            rootView = null
        }
    }

    private fun createCallButton(
        label: String,
        iconRes: Int,
        bgHex: String,
        onClick: () -> Unit
    ): LinearLayout = LinearLayout(context).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER
        minimumHeight = dp(52)
        setPadding(dp(14), dp(12), dp(14), dp(12))
        background = GradientDrawable().apply {
            setColor(Color.parseColor(bgHex))
            cornerRadius = dpF(16f)
        }
        layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        setOnClickListener { onClick() }

        val icon = ImageView(context).apply {
            setImageResource(iconRes)
            setColorFilter(Color.WHITE)
            layoutParams = LinearLayout.LayoutParams(dp(20), dp(20)).apply {
                marginEnd = dp(8)
            }
        }
        val text = TextView(context).apply {
            text = label
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        }
        addView(icon)
        addView(text)
    }

    fun updateStatus(message: String) {
        mainHandler.post {
            statusText?.text = message
        }
    }

    fun dismiss() {
        mainHandler.post {
            rootView?.let { view ->
                try {
                    windowManager.removeView(view)
                } catch (_: Exception) {
                }
            }
            rootView = null
            statusText = null
        }
    }
}
