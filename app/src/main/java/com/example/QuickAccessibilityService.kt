package com.example

import android.accessibilityservice.AccessibilityButtonController
import android.accessibilityservice.AccessibilityService
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.telephony.PhoneStateListener
import android.telephony.TelephonyCallback
import android.telephony.TelephonyManager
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

    private var floatingPill: FloatingQuickPill? = null
    private var incomingCallOverlay: IncomingCallOverlay? = null
    private var pillTempHidden = false

    private var telephonyManager: TelephonyManager? = null
    private var telephonyCallback: Any? = null

    @Suppress("DEPRECATION")
    private var legacyPhoneListener: PhoneStateListener? = null
    private var lastCallState: Int = TelephonyManager.CALL_STATE_IDLE

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
        InstantShortcutManager.refreshAppIndex(this)
        AppState.setFloatingPillEnabled(PrefsHelper.isFloatingPillEnabled(this))

        registerAccessibilityButton()
        syncFloatingPillState()
        registerCallStateMonitor()
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        // Lightweight by design — screen reading only happens on demand during Screen Translate
    }

    override fun onInterrupt() {
        InstantShortcutManager.stopListening()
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
        unregisterCallStateMonitor()
        floatingPill?.hide()
        floatingPill = null
        incomingCallOverlay?.dismiss()
        incomingCallOverlay = null
        ScreenTranslateController.dismissOverlay()
        InstantShortcutManager.stopListening()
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
                    // Nothing extra needed; OS shows/hides button automatically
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

    fun syncFloatingPillState() {
        mainHandler.post {
            val shouldShow = PrefsHelper.isFloatingPillEnabled(this) &&
                PermissionHelper.isOverlayGranted(this) &&
                !pillTempHidden &&
                !ScreenTranslateController.isOverlayShowing()

            if (shouldShow) {
                if (floatingPill == null) {
                    floatingPill = FloatingQuickPill(
                        context = this,
                        onTranslateClick = {
                            ScreenTranslateController.startScreenTranslate(this)
                        },
                        onMicClick = {
                            InstantShortcutManager.startGeneralVoiceCommand(this)
                        }
                    )
                }
                floatingPill?.show()
            } else {
                floatingPill?.hide()
            }
        }
    }

    fun setFloatingPillTemporarilyHidden(hidden: Boolean) {
        pillTempHidden = hidden
        mainHandler.post {
            if (hidden) {
                floatingPill?.hide()
            } else {
                syncFloatingPillState()
            }
        }
    }

    fun restoreFloatingPillIfEnabled() {
        pillTempHidden = false
        syncFloatingPillState()
    }

    fun triggerSystemScreenshot() {
        mainHandler.post {
            setFloatingPillTemporarilyHidden(true)
            mainHandler.postDelayed({
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                    performGlobalAction(GLOBAL_ACTION_TAKE_SCREENSHOT)
                }
                mainHandler.postDelayed({
                    restoreFloatingPillIfEnabled()
                }, 450L)
            }, 150L)
        }
    }

    private fun registerCallStateMonitor() {
        if (PermissionHelper.hasCallAndContactsPermissions(this).not() &&
            !hasReadPhoneState()
        ) {
            return
        }
        try {
            val tm = getSystemService(Context.TELEPHONY_SERVICE) as? TelephonyManager ?: return
            telephonyManager = tm
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                val cb = object : TelephonyCallback(), TelephonyCallback.CallStateListener {
                    override fun onCallStateChanged(state: Int) {
                        handleCallStateChanged(state)
                    }
                }
                telephonyCallback = cb
                tm.registerTelephonyCallback(mainExecutor, cb)
            } else {
                @Suppress("DEPRECATION")
                val listener = object : PhoneStateListener() {
                    @Deprecated("Deprecated in API 31")
                    override fun onCallStateChanged(state: Int, phoneNumber: String?) {
                        handleCallStateChanged(state)
                    }
                }
                legacyPhoneListener = listener
                @Suppress("DEPRECATION")
                tm.listen(listener, PhoneStateListener.LISTEN_CALL_STATE)
            }
        } catch (_: SecurityException) {
        } catch (_: Exception) {
        }
    }

    fun ensureCallMonitorRegistered() {
        if (telephonyCallback == null && legacyPhoneListener == null) {
            registerCallStateMonitor()
        }
    }

    private fun hasReadPhoneState(): Boolean =
        checkSelfPermission(android.Manifest.permission.READ_PHONE_STATE) ==
            android.content.pm.PackageManager.PERMISSION_GRANTED

    private fun unregisterCallStateMonitor() {
        val tm = telephonyManager ?: return
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                (telephonyCallback as? TelephonyCallback)?.let {
                    tm.unregisterTelephonyCallback(it)
                }
                telephonyCallback = null
            } else {
                @Suppress("DEPRECATION")
                legacyPhoneListener?.let {
                    tm.listen(it, PhoneStateListener.LISTEN_NONE)
                }
                legacyPhoneListener = null
            }
        } catch (_: Exception) {
        }
    }

    private fun handleCallStateChanged(state: Int) {
        if (state == lastCallState) return
        lastCallState = state
        mainHandler.post {
            when (state) {
                TelephonyManager.CALL_STATE_RINGING -> onIncomingCallRinging()
                TelephonyManager.CALL_STATE_OFFHOOK,
                TelephonyManager.CALL_STATE_IDLE -> onIncomingCallEnded()
            }
        }
    }

    private fun onIncomingCallRinging() {
        if (PermissionHelper.isOverlayGranted(this)) {
            incomingCallOverlay?.dismiss()
            val bar = IncomingCallOverlay(
                context = this,
                onAnswerClick = {
                    InstantShortcutManager.stopIncomingCallListening()
                    InstantShortcutManager.answerRingingCall(this)
                    incomingCallOverlay?.dismiss()
                    incomingCallOverlay = null
                },
                onRejectClick = {
                    InstantShortcutManager.stopIncomingCallListening()
                    InstantShortcutManager.endOrRejectCall(this)
                    incomingCallOverlay?.dismiss()
                    incomingCallOverlay = null
                }
            )
            incomingCallOverlay = bar
            bar.show()
        }
        InstantShortcutManager.startIncomingCallListening(this) { status ->
            incomingCallOverlay?.updateStatus(status)
        }
    }

    private fun onIncomingCallEnded() {
        InstantShortcutManager.stopIncomingCallListening()
        incomingCallOverlay?.dismiss()
        incomingCallOverlay = null
    }
}
