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

class VoiceListeningOverlay(
    private val context: Context,
    private val onCancel: () -> Unit
) {
    private val windowManager =
        context.getSystemService(Context.WINDOW_SERVICE) as WindowManager
    private val mainHandler = Handler(Looper.getMainLooper())
    private val density = context.resources.displayMetrics.density

    private var rootView: LinearLayout? = null
    private var messageView: TextView? = null
    private var dismissRunnable: Runnable? = null

    private fun dp(value: Int): Int = (value * density).toInt()
    private fun dpF(value: Float): Float = value * density

    fun show(initialMessage: String) {
        if (rootView != null) return

        val container = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(16), dp(12), dp(10), dp(12))
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#F20D1528"))
                cornerRadius = dpF(28f)
                setStroke(dp(1), Color.parseColor("#CC4DA3FF"))
            }
            elevation = dpF(14f)
        }

        val micIcon = ImageView(context).apply {
            setImageResource(R.drawable.ic_mic)
            setColorFilter(Color.parseColor("#FF00E5C0"))
            layoutParams = LinearLayout.LayoutParams(dp(24), dp(24)).apply {
                marginEnd = dp(10)
            }
        }
        container.addView(micIcon)

        val textView = TextView(context).apply {
            text = initialMessage
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            maxLines = 2
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        messageView = textView
        container.addView(textView)

        val closeBtn = ImageView(context).apply {
            setImageResource(R.drawable.ic_close)
            setColorFilter(Color.parseColor("#FFCBD5E1"))
            setPadding(dp(12), dp(12), dp(12), dp(12))
            minimumWidth = dp(48)
            minimumHeight = dp(48)
            contentDescription = "বাতিল"
            setOnClickListener {
                onCancel()
                dismiss()
            }
        }
        container.addView(closeBtn)

        val params = WindowManager.LayoutParams(
            context.resources.displayMetrics.widthPixels - dp(32),
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
            y = dp(96)
        }

        rootView = container
        try {
            windowManager.addView(container, params)
        } catch (_: Exception) {
            rootView = null
        }
    }

    fun updateTranscript(text: String) {
        mainHandler.post {
            messageView?.text = text
        }
    }

    fun showStatusThenDismiss(status: String, delayMs: Long) {
        mainHandler.post {
            messageView?.text = status
            dismissRunnable?.let { mainHandler.removeCallbacks(it) }
            dismissRunnable = Runnable { dismiss() }
            mainHandler.postDelayed(dismissRunnable!!, delayMs)
        }
    }

    fun dismiss() {
        mainHandler.post {
            dismissRunnable?.let { mainHandler.removeCallbacks(it) }
            dismissRunnable = null
            rootView?.let { view ->
                try {
                    windowManager.removeView(view)
                } catch (_: Exception) {
                }
            }
            rootView = null
            messageView = null
        }
    }
}
