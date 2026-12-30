package com.example

import android.accessibilityservice.AccessibilityButtonController
import android.accessibilityservice.AccessibilityService
import android.content.Intent
import android.os.Handler
import android.os.Looper
import android.view.accessibility.AccessibilityEvent

class QuickAccessibilityService : AccessibilityService() {

    companion object {
        @Volatile
        var instance: QuickAccessibilityService? = null
            private set
    }

    private val mainHandler = Handler(Looper.getMainLooper())
    private var accessibilityButtonCallback:
        AccessibilityButtonController.AccessibilityButtonCallback? = null

    private var dotTempHidden = false

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
        AppState.loadFromPrefs(this)
        registerAccessibilityButton()
        syncEdgeDotState()
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        // Lightweight: screen reading happens strictly on demand during Screen Translate
    }

    override fun onInterrupt() {
        // Nothing running in standby
    }

    override fun onUnbind(intent: Intent?): Boolean {
        cleanup()
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        cleanup()
        super.onDestroy()
    }

    private fun cleanup() {
        unregisterAccessibilityButton()
        FloatingDotManager.hide()
        ScreenTranslateController.dismissOverlay()
        instance = null
    }

    private fun registerAccessibilityButton() {
        try {
            val controller = accessibilityButtonController
            val callback = object : AccessibilityButtonController.AccessibilityButtonCallback() {
                override fun onClicked(controller: AccessibilityButtonController) {
                    ScreenTranslateController.startScreenTranslate(this@QuickAccessibilityService)
                }

                override fun onAvailabilityChanged(
                    controller: AccessibilityButtonController,
                    available: Boolean
                ) {
                    // Handled by system navigation bar
                }
            }
            accessibilityButtonCallback = callback
            controller.registerAccessibilityButtonCallback(callback)
        } catch (_: Exception) {
        }
    }

    private fun unregisterAccessibilityButton() {
        try {
            accessibilityButtonCallback?.let {
                accessibilityButtonController.unregisterAccessibilityButtonCallback(it)
            }
        } catch (_: Exception) {
        }
        accessibilityButtonCallback = null
    }

    fun syncEdgeDotState() {
        mainHandler.post {
            val shouldShow = PrefsHelper.isEdgeDotEnabled(this) &&
                PermissionHelper.isOverlayGranted(this) &&
                !dotTempHidden &&
                !ScreenTranslateController.isOverlayShowing()

            if (shouldShow) {
                FloatingDotManager.show(this)
            } else {
                FloatingDotManager.hide()
            }
        }
    }

    fun updateEdgeDotAppearance() {
        mainHandler.post {
            if (PrefsHelper.isEdgeDotEnabled(this) &&
                PermissionHelper.isOverlayGranted(this) &&
                !dotTempHidden &&
                !ScreenTranslateController.isOverlayShowing()
            ) {
                FloatingDotManager.updateAppearance(this, revealBriefly = true)
            } else {
                FloatingDotManager.hide()
            }
        }
    }

    fun setEdgeDotTemporarilyHidden(hidden: Boolean) {
        dotTempHidden = hidden
        mainHandler.post {
            if (hidden) {
                FloatingDotManager.hide()
            } else {
                syncEdgeDotState()
            }
        }
    }

    fun restoreEdgeDotIfEnabled() {
        dotTempHidden = false
        syncEdgeDotState()
    }
}
