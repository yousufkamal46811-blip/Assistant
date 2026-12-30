package com.example

import android.content.ComponentName
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Rect
import android.os.PowerManager
import android.provider.Settings
import android.text.TextUtils
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.concurrent.ConcurrentHashMap

class LineInpaintPatch(
    val rect: Rect,
    val patchBitmap: Bitmap
)

class BlockVisualStyle(
    val dominantBgColor: Int = Color.parseColor("#FF0F172A"),
    val pillBgColor: Int = Color.parseColor("#F20F172A"),
    val textColor: Int = Color.parseColor("#FFF8FAFC"),
    val avgOriginalLineHeight: Float = 0f,
    val isCenteredLabel: Boolean = false,
    val linePatches: List<LineInpaintPatch> = emptyList()
) {
    fun recyclePatches() {
        for (patch in linePatches) {
            if (!patch.patchBitmap.isRecycled) {
                patch.patchBitmap.recycle()
            }
        }
    }
}

data class DetectedTextBlock(
    val id: Int,
    val originalText: String,
    val bounds: Rect,
    val originalLineRects: List<Rect> = listOf(bounds),
    val fromOcr: Boolean = false,
    val translations: ConcurrentHashMap<String, String> = ConcurrentHashMap(),
    var visualStyle: BlockVisualStyle = BlockVisualStyle()
) {
    fun textFor(mode: String): String = when (mode) {
        LANG_ORIGINAL -> originalText
        else -> translations[mode]?.takeIf { it.isNotBlank() } ?: originalText
    }
}

const val LANG_BANGLA = "bn"
const val LANG_ENGLISH = "en"
const val LANG_ORIGINAL = "orig"

const val DOT_ACTION_TRANSLATE = "translate"
const val DOT_ACTION_LENS = "lens"

data class SetupStatus(
    val accessibilityEnabled: Boolean = false,
    val overlayGranted: Boolean = false,
    val defaultAssistantEnabled: Boolean = false,
    val batteryIgnored: Boolean = false
) {
    val completedCount: Int
        get() = listOf(
            accessibilityEnabled,
            overlayGranted,
            defaultAssistantEnabled,
            batteryIgnored
        ).count { it }
}

object AppState {
    private val _edgeDotEnabled = MutableStateFlow(false)
    val edgeDotEnabled: StateFlow<Boolean> = _edgeDotEnabled.asStateFlow()

    private val _dotSizeDp = MutableStateFlow(PrefsHelper.DEFAULT_DOT_SIZE_DP)
    val dotSizeDp: StateFlow<Int> = _dotSizeDp.asStateFlow()

    private val _dotOpacity = MutableStateFlow(PrefsHelper.DEFAULT_DOT_OPACITY)
    val dotOpacity: StateFlow<Float> = _dotOpacity.asStateFlow()

    private val _defaultTargetLang = MutableStateFlow(LANG_BANGLA)
    val defaultTargetLang: StateFlow<String> = _defaultTargetLang.asStateFlow()

    private val _dotTapAction = MutableStateFlow(DOT_ACTION_TRANSLATE)
    val dotTapAction: StateFlow<String> = _dotTapAction.asStateFlow()

    private val _dotLongPressAction = MutableStateFlow(DOT_ACTION_LENS)
    val dotLongPressAction: StateFlow<String> = _dotLongPressAction.asStateFlow()

    fun loadFromPrefs(context: Context) {
        _edgeDotEnabled.value = PrefsHelper.isEdgeDotEnabled(context)
        _dotSizeDp.value = PrefsHelper.getDotSizeDp(context)
        _dotOpacity.value = PrefsHelper.getDotOpacity(context)
        _defaultTargetLang.value = PrefsHelper.getDefaultTargetLang(context)
        _dotTapAction.value = PrefsHelper.getDotTapAction(context)
        _dotLongPressAction.value = PrefsHelper.getDotLongPressAction(context)
    }

    fun setEdgeDotEnabled(enabled: Boolean) {
        _edgeDotEnabled.value = enabled
    }

    fun setDotSizeDp(sizeDp: Int) {
        _dotSizeDp.value = sizeDp.coerceIn(PrefsHelper.MIN_DOT_SIZE_DP, PrefsHelper.MAX_DOT_SIZE_DP)
    }

    fun setDotOpacity(opacity: Float) {
        _dotOpacity.value = opacity.coerceIn(PrefsHelper.MIN_DOT_OPACITY, PrefsHelper.MAX_DOT_OPACITY)
    }

    fun setDefaultTargetLang(lang: String) {
        _defaultTargetLang.value = if (lang == LANG_ENGLISH) LANG_ENGLISH else LANG_BANGLA
    }

    fun setDotTapAction(action: String) {
        _dotTapAction.value = if (action == DOT_ACTION_LENS) DOT_ACTION_LENS else DOT_ACTION_TRANSLATE
    }

    fun setDotLongPressAction(action: String) {
        _dotLongPressAction.value = if (action == DOT_ACTION_TRANSLATE) DOT_ACTION_TRANSLATE else DOT_ACTION_LENS
    }
}

object PrefsHelper {
    private const val PREF_NAME = "bangla_quick_assist_prefs"
    private const val KEY_EDGE_DOT = "floating_pill_enabled"
    private const val KEY_DOT_SIZE_DP = "dot_size_dp"
    private const val KEY_DOT_OPACITY = "dot_opacity"
    private const val KEY_DEFAULT_TARGET_LANG = "default_target_lang"
    private const val KEY_PILL_Y_RATIO = "pill_y_ratio"
    private const val KEY_PILL_ON_RIGHT = "pill_on_right"
    private const val KEY_DOT_TAP_ACTION = "dot_tap_action"
    private const val KEY_DOT_LONG_PRESS_ACTION = "dot_long_press_action"

    const val MIN_DOT_SIZE_DP = 8
    const val MAX_DOT_SIZE_DP = 24
    const val DEFAULT_DOT_SIZE_DP = 13

    const val MIN_DOT_OPACITY = 0.18f
    const val MAX_DOT_OPACITY = 0.90f
    const val DEFAULT_DOT_OPACITY = 0.35f

    private fun prefs(context: Context) =
        context.applicationContext.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)

    fun isEdgeDotEnabled(context: Context): Boolean =
        prefs(context).getBoolean(KEY_EDGE_DOT, false)

    fun setEdgeDotEnabled(context: Context, enabled: Boolean) {
        prefs(context).edit().putBoolean(KEY_EDGE_DOT, enabled).apply()
        AppState.setEdgeDotEnabled(enabled)
    }

    fun getDotSizeDp(context: Context): Int =
        prefs(context).getInt(KEY_DOT_SIZE_DP, DEFAULT_DOT_SIZE_DP)
            .coerceIn(MIN_DOT_SIZE_DP, MAX_DOT_SIZE_DP)

    fun setDotSizeDp(context: Context, sizeDp: Int) {
        val clamped = sizeDp.coerceIn(MIN_DOT_SIZE_DP, MAX_DOT_SIZE_DP)
        prefs(context).edit().putInt(KEY_DOT_SIZE_DP, clamped).apply()
        AppState.setDotSizeDp(clamped)
    }

    fun getDotOpacity(context: Context): Float =
        prefs(context).getFloat(KEY_DOT_OPACITY, DEFAULT_DOT_OPACITY)
            .coerceIn(MIN_DOT_OPACITY, MAX_DOT_OPACITY)

    fun setDotOpacity(context: Context, opacity: Float) {
        val clamped = opacity.coerceIn(MIN_DOT_OPACITY, MAX_DOT_OPACITY)
        prefs(context).edit().putFloat(KEY_DOT_OPACITY, clamped).apply()
        AppState.setDotOpacity(clamped)
    }

    fun getDefaultTargetLang(context: Context): String {
        val value = prefs(context).getString(KEY_DEFAULT_TARGET_LANG, LANG_BANGLA)
        return if (value == LANG_ENGLISH) LANG_ENGLISH else LANG_BANGLA
    }

    fun setDefaultTargetLang(context: Context, lang: String) {
        val normalized = if (lang == LANG_ENGLISH) LANG_ENGLISH else LANG_BANGLA
        prefs(context).edit().putString(KEY_DEFAULT_TARGET_LANG, normalized).apply()
        AppState.setDefaultTargetLang(normalized)
    }

    fun getDotTapAction(context: Context): String {
        val value = prefs(context).getString(KEY_DOT_TAP_ACTION, DOT_ACTION_TRANSLATE)
        return if (value == DOT_ACTION_LENS) DOT_ACTION_LENS else DOT_ACTION_TRANSLATE
    }

    fun setDotTapAction(context: Context, action: String) {
        val normalized = if (action == DOT_ACTION_LENS) DOT_ACTION_LENS else DOT_ACTION_TRANSLATE
        prefs(context).edit().putString(KEY_DOT_TAP_ACTION, normalized).apply()
        AppState.setDotTapAction(normalized)
    }

    fun getDotLongPressAction(context: Context): String {
        val value = prefs(context).getString(KEY_DOT_LONG_PRESS_ACTION, DOT_ACTION_LENS)
        return if (value == DOT_ACTION_TRANSLATE) DOT_ACTION_TRANSLATE else DOT_ACTION_LENS
    }

    fun setDotLongPressAction(context: Context, action: String) {
        val normalized = if (action == DOT_ACTION_TRANSLATE) DOT_ACTION_TRANSLATE else DOT_ACTION_LENS
        prefs(context).edit().putString(KEY_DOT_LONG_PRESS_ACTION, normalized).apply()
        AppState.setDotLongPressAction(normalized)
    }

    fun getPillYRatio(context: Context): Float =
        prefs(context).getFloat(KEY_PILL_Y_RATIO, 0.42f).coerceIn(0.08f, 0.88f)

    fun isPillOnRight(context: Context): Boolean =
        prefs(context).getBoolean(KEY_PILL_ON_RIGHT, true)

    fun savePillPosition(context: Context, yRatio: Float, onRight: Boolean) {
        prefs(context).edit()
            .putFloat(KEY_PILL_Y_RATIO, yRatio.coerceIn(0.08f, 0.88f))
            .putBoolean(KEY_PILL_ON_RIGHT, onRight)
            .apply()
    }
}

object PermissionHelper {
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

    fun isBatteryOptimizationIgnored(context: Context): Boolean {
        val pm = context.getSystemService(Context.POWER_SERVICE) as? PowerManager ?: return false
        return pm.isIgnoringBatteryOptimizations(context.packageName)
    }

    fun readSetupStatus(context: Context): SetupStatus = SetupStatus(
        accessibilityEnabled = isAccessibilityEnabled(context),
        overlayGranted = isOverlayGranted(context),
        defaultAssistantEnabled = isDefaultAssistant(context),
        batteryIgnored = isBatteryOptimizationIgnored(context)
    )
}
