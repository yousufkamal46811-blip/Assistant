package com.example

import android.Manifest
import android.content.ComponentName
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Rect
import android.os.PowerManager
import android.provider.Settings
import android.text.TextUtils
import androidx.core.content.ContextCompat
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

data class TranslationBlock(
    val id: Int,
    val originalText: String,
    val translatedText: String,
    val bounds: Rect,
    val fromOcr: Boolean = false
)

data class SetupStatus(
    val accessibilityEnabled: Boolean = false,
    val defaultAssistantEnabled: Boolean = false,
    val overlayGranted: Boolean = false,
    val micAndCallGranted: Boolean = false,
    val batteryIgnored: Boolean = false,
    val floatingPillEnabled: Boolean = false
) {
    val completedCount: Int
        get() = listOf(
            accessibilityEnabled,
            defaultAssistantEnabled,
            overlayGranted,
            micAndCallGranted,
            batteryIgnored
        ).count { it }
}

object AppState {
    private val _isListening = MutableStateFlow(false)
    val isListening: StateFlow<Boolean> = _isListening.asStateFlow()

    private val _recognizedText = MutableStateFlow("")
    val recognizedText: StateFlow<String> = _recognizedText.asStateFlow()

    private val _lastCommandFeedback = MutableStateFlow("")
    val lastCommandFeedback: StateFlow<String> = _lastCommandFeedback.asStateFlow()

    private val _floatingPillEnabled = MutableStateFlow(false)
    val floatingPillEnabled: StateFlow<Boolean> = _floatingPillEnabled.asStateFlow()

    fun setListening(listening: Boolean) {
        _isListening.value = listening
    }

    fun setRecognizedText(text: String) {
        _recognizedText.value = text
    }

    fun setLastCommandFeedback(feedback: String) {
        _lastCommandFeedback.value = feedback
    }

    fun setFloatingPillEnabled(enabled: Boolean) {
        _floatingPillEnabled.value = enabled
    }
}

object PrefsHelper {
    private const val PREF_NAME = "bangla_quick_assist_prefs"
    private const val KEY_FLOATING_PILL = "floating_pill_enabled"
    private const val KEY_PILL_Y_RATIO = "pill_y_ratio"
    private const val KEY_PILL_ON_RIGHT = "pill_on_right"

    private fun prefs(context: Context) =
        context.applicationContext.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)

    fun isFloatingPillEnabled(context: Context): Boolean =
        prefs(context).getBoolean(KEY_FLOATING_PILL, false)

    fun setFloatingPillEnabled(context: Context, enabled: Boolean) {
        prefs(context).edit().putBoolean(KEY_FLOATING_PILL, enabled).apply()
        AppState.setFloatingPillEnabled(enabled)
    }

    fun getPillYRatio(context: Context): Float =
        prefs(context).getFloat(KEY_PILL_Y_RATIO, 0.42f).coerceIn(0.1f, 0.85f)

    fun isPillOnRight(context: Context): Boolean =
        prefs(context).getBoolean(KEY_PILL_ON_RIGHT, true)

    fun savePillPosition(context: Context, yRatio: Float, onRight: Boolean) {
        prefs(context).edit()
            .putFloat(KEY_PILL_Y_RATIO, yRatio.coerceIn(0.1f, 0.85f))
            .putBoolean(KEY_PILL_ON_RIGHT, onRight)
            .apply()
    }
}

object PermissionHelper {
    val runtimePermissions = arrayOf(
        Manifest.permission.RECORD_AUDIO,
        Manifest.permission.READ_PHONE_STATE,
        Manifest.permission.ANSWER_PHONE_CALLS,
        Manifest.permission.CALL_PHONE,
        Manifest.permission.READ_CONTACTS
    )

    fun isAccessibilityEnabled(context: Context): Boolean {
        if (QuickAccessibilityService.instance != null) return true
        val expectedComponent = ComponentName(context, QuickAccessibilityService::class.java)
        val enabledServices = Settings.Secure.getString(
            context.contentResolver,
            Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES
        ) ?: return false
        val splitter = TextUtils.SimpleStringSplitter(':')
        splitter.setString(enabledServices)
        while (splitter.hasNext()) {
            val componentName = ComponentName.unflattenFromString(splitter.next())
            if (componentName == expectedComponent) return true
        }
        return false
    }

    fun isDefaultAssistant(context: Context): Boolean {
        val assistant = Settings.Secure.getString(context.contentResolver, "assistant")
        val voiceService = Settings.Secure.getString(
            context.contentResolver,
            "voice_interaction_service"
        )
        val pkg = context.packageName
        return (!assistant.isNullOrBlank() && assistant.contains(pkg)) ||
            (!voiceService.isNullOrBlank() && voiceService.contains(pkg))
    }

    fun isOverlayGranted(context: Context): Boolean =
        Settings.canDrawOverlays(context)

    fun hasMicPermission(context: Context): Boolean =
        ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.RECORD_AUDIO
        ) == PackageManager.PERMISSION_GRANTED

    fun hasCallAndContactsPermissions(context: Context): Boolean =
        ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.READ_PHONE_STATE
        ) == PackageManager.PERMISSION_GRANTED &&
            ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.ANSWER_PHONE_CALLS
            ) == PackageManager.PERMISSION_GRANTED &&
            ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.CALL_PHONE
            ) == PackageManager.PERMISSION_GRANTED &&
            ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.READ_CONTACTS
            ) == PackageManager.PERMISSION_GRANTED

    fun isAllMicAndCallGranted(context: Context): Boolean =
        runtimePermissions.all {
            ContextCompat.checkSelfPermission(context, it) == PackageManager.PERMISSION_GRANTED
        }

    fun isBatteryOptimizationIgnored(context: Context): Boolean {
        val pm = context.getSystemService(Context.POWER_SERVICE) as? PowerManager ?: return false
        return pm.isIgnoringBatteryOptimizations(context.packageName)
    }

    fun readSetupStatus(context: Context): SetupStatus = SetupStatus(
        accessibilityEnabled = isAccessibilityEnabled(context),
        defaultAssistantEnabled = isDefaultAssistant(context),
        overlayGranted = isOverlayGranted(context),
        micAndCallGranted = isAllMicAndCallGranted(context),
        batteryIgnored = isBatteryOptimizationIgnored(context),
        floatingPillEnabled = PrefsHelper.isFloatingPillEnabled(context)
    )
}
