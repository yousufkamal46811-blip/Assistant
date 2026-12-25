package com.example

import android.Manifest
import android.annotation.SuppressLint
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.ContactsContract
import android.provider.Settings
import android.speech.RecognitionListener
import android.speech.RecognitionService
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.telecom.TelecomManager
import android.widget.Toast
import androidx.core.content.ContextCompat
import java.util.Locale

object InstantShortcutManager {
    private val mainHandler = Handler(Looper.getMainLooper())
    private var speechRecognizer: SpeechRecognizer? = null
    private var partialDebounceRunnable: Runnable? = null
    private var ringRestartRunnable: Runnable? = null
    private var activeVoiceOverlay: VoiceListeningOverlay? = null

    private var isCallMode = false
    private var isRingingActive = false
    private var commandExecutedForSession = false
    private var latestPartialText = ""
    private var isTorchOn = false

    private data class AppEntry(
        val packageName: String,
        val labelLower: String
    )

    @Volatile
    private var cachedApps: List<AppEntry> = emptyList()

    private val banglaToEnglishDigits = mapOf(
        '০' to '0', '১' to '1', '২' to '2', '৩' to '3', '৪' to '4',
        '৫' to '5', '৬' to '6', '৭' to '7', '৮' to '8', '৯' to '9'
    )

    private val knownAppAliases: Map<String, List<String>> = mapOf(
        "youtube" to listOf("ইউটিউব", "youtube", "you tube", "ইয়ুটিউব", "উটিউব"),
        "telegram" to listOf("টেলিগ্রাম", "telegram", "টেলিগাম", "টেলি"),
        "whatsapp" to listOf("হোয়াটসঅ্যাপ", "হোয়াটসঅ্যাপ", "whatsapp", "whats app", "ওয়াটসঅ্যাপ", "হোয়াটস আপ"),
        "messenger" to listOf("মেসেঞ্জার", "messenger", "ম্যাসেঞ্জার", "ম্যাসেন্জার"),
        "facebook" to listOf("ফেসবুক", "facebook", "fb", "ফেইসবুক", "ফেস বুক"),
        "chrome" to listOf("ক্রোম", "chrome", "ব্রাউজার", "browser", "গুগল ক্রোম"),
        "camera" to listOf("ক্যামেরা", "camera", "ক্যাম"),
        "gallery" to listOf("গ্যালারি", "gallery", "ফটো", "photos", "ছবি", "অ্যালবাম", "album"),
        "tiktok" to listOf("টিকটক", "tiktok", "tik tok", "টিক টক"),
        "imo" to listOf("ইমো", "imo", "ইমু"),
        "settings" to listOf("সেটিংস", "settings", "সেটিং"),
        "maps" to listOf("ম্যাপ", "ম্যাপস", "maps", "google maps"),
        "play store" to listOf("প্লে স্টোর", "প্লেস্টোর", "play store"),
        "calculator" to listOf("ক্যালকুলেটর", "calculator", "হিসাব"),
        "clock" to listOf("ঘড়ি", "ঘড়ি", "ক্লক", "অ্যালার্ম", "alarm", "clock"),
        "phone" to listOf("ডায়ালার", "ডায়ালার", "ফোন অ্যাপ", "dialer")
    )

    fun refreshAppIndex(context: Context) {
        try {
            val pm = context.packageManager
            val launcherIntent = Intent(Intent.ACTION_MAIN).apply {
                addCategory(Intent.CATEGORY_LAUNCHER)
            }
            val resolved = pm.queryIntentActivities(launcherIntent, PackageManager.MATCH_ALL)
            cachedApps = resolved.mapNotNull { info ->
                val pkg = info.activityInfo?.packageName ?: return@mapNotNull null
                val label = info.loadLabel(pm)?.toString()?.trim()?.lowercase(Locale.ROOT)
                    ?: return@mapNotNull null
                AppEntry(pkg, label)
            }.distinctBy { it.packageName }
        } catch (_: Exception) {
        }
    }

    fun startGeneralVoiceCommand(context: Context, showFloatingOverlay: Boolean = true) {
        val appContext = context.applicationContext
        if (!PermissionHelper.hasMicPermission(appContext)) {
            mainHandler.post {
                Toast.makeText(
                    appContext,
                    "প্রথমে মাইক্রোফোন পারমিশন দিন",
                    Toast.LENGTH_SHORT
                ).show()
            }
            return
        }

        mainHandler.post {
            stopListening()
            isCallMode = false
            isRingingActive = false
            commandExecutedForSession = false
            latestPartialText = ""
            AppState.setRecognizedText("")
            AppState.setLastCommandFeedback("শুনছি... বাংলায় কমান্ড বলুন")

            if (showFloatingOverlay && Settings.canDrawOverlays(appContext)) {
                val overlay = VoiceListeningOverlay(
                    context = appContext,
                    onCancel = { stopListening() }
                )
                activeVoiceOverlay = overlay
                overlay.show("শুনছি... কমান্ড বলুন")
            }

            beginRecognition(appContext)
        }
    }

    fun startIncomingCallListening(context: Context, onCallStatusUpdate: (String) -> Unit) {
        val appContext = context.applicationContext
        if (!PermissionHelper.hasMicPermission(appContext)) {
            onCallStatusUpdate("মাইক পারমিশন নেই — বাটন চাপুন")
            return
        }
        mainHandler.post {
            stopListeningInternal(keepCallState = true)
            isCallMode = true
            isRingingActive = true
            commandExecutedForSession = false
            latestPartialText = ""
            onCallStatusUpdate("শুনছি: \"কল ধরো\" / \"কল কাটো\"")
            beginRecognition(appContext, onCallStatusUpdate)
        }
    }

    fun stopIncomingCallListening() {
        mainHandler.post {
            isRingingActive = false
            isCallMode = false
            stopListeningInternal(keepCallState = false)
        }
    }

    fun stopListening() {
        mainHandler.post {
            isRingingActive = false
            isCallMode = false
            stopListeningInternal(keepCallState = false)
        }
    }

    private fun stopListeningInternal(keepCallState: Boolean) {
        partialDebounceRunnable?.let { mainHandler.removeCallbacks(it) }
        partialDebounceRunnable = null
        ringRestartRunnable?.let { mainHandler.removeCallbacks(it) }
        ringRestartRunnable = null
        try {
            speechRecognizer?.cancel()
            speechRecognizer?.destroy()
        } catch (_: Exception) {
        }
        speechRecognizer = null
        if (!keepCallState) {
            activeVoiceOverlay?.dismiss()
            activeVoiceOverlay = null
        }
        AppState.setListening(false)
    }

    private fun beginRecognition(
        context: Context,
        onCallStatusUpdate: ((String) -> Unit)? = null
    ) {
        if (!SpeechRecognizer.isRecognitionAvailable(context)) {
            val msg = "ডিভাইসে Speech Recognizer পাওয়া যায়নি"
            AppState.setLastCommandFeedback(msg)
            onCallStatusUpdate?.invoke(msg)
            activeVoiceOverlay?.dismiss()
            activeVoiceOverlay = null
            return
        }

        val component = findPreferredRecognizerComponent(context)
        val recognizer = try {
            if (component != null) {
                SpeechRecognizer.createSpeechRecognizer(context, component)
            } else {
                SpeechRecognizer.createSpeechRecognizer(context)
            }
        } catch (_: Exception) {
            SpeechRecognizer.createSpeechRecognizer(context)
        }

        speechRecognizer = recognizer
        recognizer.setRecognitionListener(object : RecognitionListener {
            override fun onReadyForSpeech(params: Bundle?) {
                AppState.setListening(true)
            }

            override fun onBeginningOfSpeech() {
                AppState.setListening(true)
            }

            override fun onRmsChanged(rmsdB: Float) {}
            override fun onBufferReceived(buffer: ByteArray?) {}

            override fun onEndOfSpeech() {
                AppState.setListening(false)
            }

            override fun onError(error: Int) {
                AppState.setListening(false)
                if (isCallMode && isRingingActive && !commandExecutedForSession) {
                    // Restart listening gently while phone is still ringing
                    ringRestartRunnable?.let { mainHandler.removeCallbacks(it) }
                    ringRestartRunnable = Runnable {
                        if (isCallMode && isRingingActive && !commandExecutedForSession) {
                            beginRecognition(context, onCallStatusUpdate)
                        }
                    }
                    mainHandler.postDelayed(ringRestartRunnable!!, 250L)
                    return
                }
                if (!commandExecutedForSession) {
                    val feedback = when (error) {
                        SpeechRecognizer.ERROR_NO_MATCH -> "কিছু বোঝা যায়নি, আবার বলুন"
                        SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> "সময় শেষ, আবার চেষ্টা করুন"
                        SpeechRecognizer.ERROR_AUDIO -> "মাইক্রোফোন ব্যস্ত"
                        SpeechRecognizer.ERROR_NETWORK,
                        SpeechRecognizer.ERROR_NETWORK_TIMEOUT -> "ভয়েস নেটওয়ার্ক পাওয়া যায়নি"
                        else -> "ভয়েস চালু করা যায়নি ($error)"
                    }
                    AppState.setLastCommandFeedback(feedback)
                    activeVoiceOverlay?.showStatusThenDismiss(feedback, 1000L)
                    activeVoiceOverlay = null
                }
            }

            override fun onResults(results: Bundle?) {
                partialDebounceRunnable?.let { mainHandler.removeCallbacks(it) }
                partialDebounceRunnable = null
                val matches = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                val spoken = matches?.firstOrNull()?.trim().orEmpty().ifEmpty { latestPartialText }
                if (spoken.isNotBlank() && !commandExecutedForSession) {
                    AppState.setRecognizedText(spoken)
                    handleSpokenText(context, spoken, isFinal = true, onCallStatusUpdate)
                }
            }

            override fun onPartialResults(partialResults: Bundle?) {
                val matches =
                    partialResults?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                val partial = matches?.firstOrNull()?.trim().orEmpty()
                if (partial.isBlank() || commandExecutedForSession) return
                latestPartialText = partial
                AppState.setRecognizedText(partial)
                activeVoiceOverlay?.updateTranscript(partial)

                // Ultra-fast instant match for incoming call commands without waiting
                if (isCallMode && isRingingActive) {
                    if (tryExecuteCallCommand(context, partial, onCallStatusUpdate)) {
                        commandExecutedForSession = true
                        stopIncomingCallListening()
                        return
                    }
                }

                // General mode: execute after 500ms pause on partial results
                partialDebounceRunnable?.let { mainHandler.removeCallbacks(it) }
                partialDebounceRunnable = Runnable {
                    if (!commandExecutedForSession && latestPartialText.isNotBlank()) {
                        handleSpokenText(
                            context,
                            latestPartialText,
                            isFinal = false,
                            onCallStatusUpdate
                        )
                    }
                }
                mainHandler.postDelayed(partialDebounceRunnable!!, 500L)
            }

            override fun onEvent(eventType: Int, params: Bundle?) {}
        })

        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(
                RecognizerIntent.EXTRA_LANGUAGE_MODEL,
                RecognizerIntent.LANGUAGE_MODEL_FREE_FORM
            )
            putExtra(RecognizerIntent.EXTRA_LANGUAGE, "bn-BD")
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_PREFERENCE, "bn-BD")
            putExtra(RecognizerIntent.EXTRA_ONLY_RETURN_LANGUAGE_PREFERENCE, false)
            putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
            putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 3)
            putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS, 700L)
            putExtra(
                RecognizerIntent.EXTRA_SPEECH_INPUT_POSSIBLY_COMPLETE_SILENCE_LENGTH_MILLIS,
                500L
            )
        }

        try {
            recognizer.startListening(intent)
        } catch (_: Exception) {
            AppState.setLastCommandFeedback("ভয়েস রেকগনিশন শুরু হয়নি")
        }
    }

    private fun findPreferredRecognizerComponent(context: Context): ComponentName? {
        return try {
            val services = context.packageManager.queryIntentServices(
                Intent(RecognitionService.SERVICE_INTERFACE),
                0
            )
            val preferredPackages = listOf(
                "com.google.android.googlequicksearchbox",
                "com.google.android.tts"
            )
            for (pkg in preferredPackages) {
                val match = services.firstOrNull { it.serviceInfo.packageName == pkg }
                if (match != null) {
                    return ComponentName(match.serviceInfo.packageName, match.serviceInfo.name)
                }
            }
            null
        } catch (_: Exception) {
            null
        }
    }

    private fun handleSpokenText(
        context: Context,
        spokenRaw: String,
        isFinal: Boolean,
        onCallStatusUpdate: ((String) -> Unit)?
    ) {
        if (isCallMode) {
            val handled = tryExecuteCallCommand(context, spokenRaw, onCallStatusUpdate)
            if (handled) {
                commandExecutedForSession = true
                stopIncomingCallListening()
            } else if (isFinal && isRingingActive) {
                // Keep listening while still ringing
                beginRecognition(context, onCallStatusUpdate)
            }
            return
        }

        val feedback = executeGeneralCommand(context, spokenRaw)
        if (feedback != null) {
            commandExecutedForSession = true
            AppState.setLastCommandFeedback(feedback)
            AppState.setListening(false)
            activeVoiceOverlay?.showStatusThenDismiss(feedback, 900L)
            activeVoiceOverlay = null
            try {
                speechRecognizer?.cancel()
                speechRecognizer?.destroy()
            } catch (_: Exception) {
            }
            speechRecognizer = null
        } else if (isFinal) {
            val unknown = "কমান্ড মেলেনি: \"$spokenRaw\""
            AppState.setLastCommandFeedback(unknown)
            activeVoiceOverlay?.showStatusThenDismiss(unknown, 1300L)
            activeVoiceOverlay = null
            AppState.setListening(false)
        }
    }

    private fun tryExecuteCallCommand(
        context: Context,
        rawText: String,
        onCallStatusUpdate: ((String) -> Unit)?
    ): Boolean {
        val text = rawText.lowercase(Locale.ROOT).trim()
        val answerKeywords = listOf(
            "কল ধরো", "কল ধর", "ধরো", "ধর", "রিসিভ", "রিসিভ করো",
            "receive", "answer", "pick up", "hello", "হ্যালো", "কল তোলো"
        )
        val cutKeywords = listOf(
            "কল কাটো", "কল কাট", "কেটে দাও", "কাটো", "কাট",
            "reject", "decline", "cut", "end call", "বন্ধ করো"
        )

        return when {
            answerKeywords.any { text.contains(it) } -> {
                val ok = answerRingingCall(context)
                val msg = if (ok) "কল ধরা হচ্ছে..." else "কল ধরা যায়নি"
                AppState.setLastCommandFeedback(msg)
                onCallStatusUpdate?.invoke(msg)
                true
            }
            cutKeywords.any { text.contains(it) } -> {
                val ok = endOrRejectCall(context)
                val msg = if (ok) "কল কেটে দেওয়া হয়েছে" else "কল কাটা যায়নি"
                AppState.setLastCommandFeedback(msg)
                onCallStatusUpdate?.invoke(msg)
                true
            }
            else -> false
        }
    }

    @SuppressLint("MissingPermission")
    fun answerRingingCall(context: Context): Boolean {
        if (ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.ANSWER_PHONE_CALLS
            ) != PackageManager.PERMISSION_GRANTED
        ) {
            Toast.makeText(context, "কল রিসিভ পারমিশন নেই", Toast.LENGTH_SHORT).show()
            return false
        }
        return try {
            val telecom = context.getSystemService(Context.TELECOM_SERVICE) as TelecomManager
            @Suppress("DEPRECATION")
            telecom.acceptRingingCall()
            true
        } catch (_: Exception) {
            false
        }
    }

    @SuppressLint("MissingPermission")
    fun endOrRejectCall(context: Context): Boolean {
        if (ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.ANSWER_PHONE_CALLS
            ) != PackageManager.PERMISSION_GRANTED
        ) {
            Toast.makeText(context, "কল কাটার পারমিশন নেই", Toast.LENGTH_SHORT).show()
            return false
        }
        return try {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.P) return false
            val telecom = context.getSystemService(Context.TELECOM_SERVICE) as TelecomManager
            @Suppress("DEPRECATION")
            telecom.endCall()
        } catch (_: Exception) {
            false
        }
    }

    fun executeGeneralCommand(context: Context, rawText: String): String? {
        val text = rawText.lowercase(Locale.ROOT).trim()

        // 1. Voice Screen Translate
        if (text.contains("ট্রান্সলেট") || text.contains("বাংলা করো") ||
            text.contains("অনুবাদ") || text.contains("translate")
        ) {
            activeVoiceOverlay?.dismiss()
            activeVoiceOverlay = null
            mainHandler.postDelayed({
                ScreenTranslateController.startScreenTranslate(context)
            }, 150L)
            return "স্ক্রিন বাংলায় অনুবাদ শুরু হচ্ছে..."
        }

        // 2. System Screenshot
        if (text.contains("স্ক্রিনশট") || text.contains("স্ক্রিন শট") ||
            text.contains("screenshot") || text.contains("screen shot")
        ) {
            activeVoiceOverlay?.dismiss()
            activeVoiceOverlay = null
            val service = QuickAccessibilityService.instance
            return if (service != null) {
                service.triggerSystemScreenshot()
                "স্ক্রিনশট নেওয়া হচ্ছে..."
            } else {
                "স্ক্রিনশট নিতে Accessibility চালু করুন"
            }
        }

        // 3. Flashlight / Torch
        val turnOffLight = (text.contains("লাইট") || text.contains("টর্চ") ||
            text.contains("ফ্ল্যাশ") || text.contains("light") || text.contains("torch")) &&
            (text.contains("বন্ধ") || text.contains("নিভাও") || text.contains("অফ") ||
                text.contains("off") || text.contains("close") || text.contains("নেভাও"))
        if (turnOffLight) {
            return if (setFlashlight(context, false)) "লাইট বন্ধ করা হয়েছে" else "টর্চ পাওয়া যায়নি"
        }
        val turnOnLight = (text.contains("লাইট") || text.contains("টর্চ") ||
            text.contains("ফ্ল্যাশ") || text.contains("light") || text.contains("torch")) &&
            (text.contains("জ্বালাও") || text.contains("জাল") || text.contains("অন") ||
                text.contains("on") || text.contains("খোলো") || text.contains("ওপেন") ||
                text.contains("চালু"))
        if (turnOnLight) {
            return if (setFlashlight(context, true)) "লাইট জ্বালানো হয়েছে" else "টর্চ পাওয়া যায়নি"
        }

        // 4. Outgoing Call ("[নাম]-কে কল করো" or "০১৭... নম্বরে কল করো")
        if (text.contains("কল করো") || text.contains("কল দাও") ||
            text.contains("ফোন করো") || text.contains("ফোন দাও") ||
            text.contains("call ")
        ) {
            return handleOutgoingCall(context, rawText)
        }

        // 5. Instant App Launch
        val launchedApp = tryLaunchAppByQuery(context, text)
        if (launchedApp != null) {
            return "$launchedApp চালু হচ্ছে..."
        }

        return null
    }

    private fun setFlashlight(context: Context, enable: Boolean): Boolean {
        return try {
            val cameraManager = context.getSystemService(Context.CAMERA_SERVICE) as CameraManager
            val cameraId = cameraManager.cameraIdList.firstOrNull { id ->
                val chars = cameraManager.getCameraCharacteristics(id)
                val hasFlash = chars.get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true
                val facing = chars.get(CameraCharacteristics.LENS_FACING)
                hasFlash && facing == CameraCharacteristics.LENS_FACING_BACK
            } ?: cameraManager.cameraIdList.firstOrNull { id ->
                cameraManager.getCameraCharacteristics(id)
                    .get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true
            } ?: return false

            cameraManager.setTorchMode(cameraId, enable)
            isTorchOn = enable
            true
        } catch (_: Exception) {
            false
        }
    }

    private fun tryLaunchAppByQuery(context: Context, text: String): String? {
        if (cachedApps.isEmpty()) {
            refreshAppIndex(context)
        }

        // Settings shortcut works directly via Intent
        if (knownAppAliases["settings"]!!.any { text.contains(it) }) {
            return try {
                val intent = Intent(Settings.ACTION_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                context.startActivity(intent)
                "সেটিংস"
            } catch (_: Exception) {
                null
            }
        }

        // Special package matching for Telegram (matches all *telegram* variants)
        if (knownAppAliases["telegram"]!!.any { text.contains(it) }) {
            val match = cachedApps.firstOrNull {
                it.packageName.contains("telegram", ignoreCase = true) ||
                    it.labelLower.contains("telegram")
            }
            if (match != null && launchPackage(context, match.packageName)) {
                return "টেলিগ্রাম"
            }
        }

        // Check known Bangla + English aliases
        for ((key, aliases) in knownAppAliases) {
            if (aliases.any { text.contains(it) }) {
                val match = cachedApps.firstOrNull { app ->
                    app.labelLower.contains(key) ||
                        app.packageName.lowercase(Locale.ROOT).contains(key.replace(" ", ""))
                }
                if (match != null && launchPackage(context, match.packageName)) {
                    return key.replaceFirstChar { it.uppercase(Locale.ROOT) }
                }
                // Try well-known package names if label localized
                val fallbackPkg = when (key) {
                    "youtube" -> "com.google.android.youtube"
                    "whatsapp" -> "com.whatsapp"
                    "messenger" -> "com.facebook.orca"
                    "facebook" -> "com.facebook.katana"
                    "chrome" -> "com.android.chrome"
                    "tiktok" -> "com.zhiliaoapp.musically"
                    "imo" -> "com.imo.android.imoim"
                    "maps" -> "com.google.android.apps.maps"
                    "play store" -> "com.android.vending"
                    else -> null
                }
                if (fallbackPkg != null && launchPackage(context, fallbackPkg)) {
                    return key.replaceFirstChar { it.uppercase(Locale.ROOT) }
                }
            }
        }

        // Strip common launch verbs and fuzzy match against any installed app
        val cleaned = text
            .replace("ওপেন করো", "")
            .replace("ওপেন কর", "")
            .replace("খোলো", "")
            .replace("খুলো", "")
            .replace("খোল", "")
            .replace("চালু করো", "")
            .replace("চালু কর", "")
            .replace("open", "")
            .replace("launch", "")
            .trim()
        if (cleaned.length >= 2) {
            val transliterated = transliterateBanglaApprox(cleaned)
            val app = cachedApps.firstOrNull { entry ->
                entry.labelLower == cleaned ||
                    entry.labelLower.contains(cleaned) ||
                    (transliterated.length >= 3 && entry.labelLower.contains(transliterated))
            }
            if (app != null && launchPackage(context, app.packageName)) {
                return app.labelLower.replaceFirstChar { it.uppercase(Locale.ROOT) }
            }
        }

        return null
    }

    private fun launchPackage(context: Context, packageName: String): Boolean {
        return try {
            val intent = context.packageManager.getLaunchIntentForPackage(packageName)
                ?: return false
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
            context.startActivity(intent)
            true
        } catch (_: Exception) {
            false
        }
    }

    private fun handleOutgoingCall(context: Context, rawText: String): String {
        if (ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.CALL_PHONE
            ) != PackageManager.PERMISSION_GRANTED
        ) {
            return "কল করার পারমিশন নেই"
        }

        // Convert Bangla digits ०-९ to ASCII 0-9 and extract phone digits
        val normalizedDigits = rawText.map { banglaToEnglishDigits[it] ?: it }.joinToString("")
        val directDigits = normalizedDigits.filter { it.isDigit() || it == '+' }
        if (directDigits.count { it.isDigit() } >= 5) {
            return placeDirectCall(context, directDigits, directDigits)
        }

        // Extract contact name by removing call phrase & suffix "-কে"
        var targetName = rawText.lowercase(Locale.ROOT)
            .replace("নম্বরে", "")
            .replace("কল করো", "")
            .replace("কল দাও", "")
            .replace("ফোন করো", "")
            .replace("ফোন দাও", "")
            .replace("call", "")
            .trim()
        if (targetName.endsWith("কে") && targetName.length > 2) {
            targetName = targetName.removeSuffix("কে").trim()
        }
        if (targetName.endsWith("রে") && targetName.length > 2) {
            targetName = targetName.removeSuffix("রে").trim()
        }
        if (targetName.isBlank()) {
            return "কাকে কল করবেন তা বুঝতে পারিনি"
        }

        if (ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.READ_CONTACTS
            ) != PackageManager.PERMISSION_GRANTED
        ) {
            return "কন্টাক্ট পারমিশন নেই"
        }

        val contact = findBestContactMatch(context, targetName)
            ?: return "\"$targetName\" নামে কন্টাক্ট পাওয়া যায়নি"
        return placeDirectCall(context, contact.second, contact.first)
    }

    private fun findBestContactMatch(context: Context, queryName: String): Pair<String, String>? {
        val queryLower = queryName.lowercase(Locale.ROOT).trim()
        val queryLatin = transliterateBanglaApprox(queryLower)
        var bestMatch: Pair<String, String>? = null
        var bestScore = 0

        try {
            val cursor = context.contentResolver.query(
                ContactsContract.CommonDataKinds.Phone.CONTENT_URI,
                arrayOf(
                    ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME,
                    ContactsContract.CommonDataKinds.Phone.NUMBER
                ),
                null,
                null,
                null
            )
            cursor?.use {
                val nameIdx =
                    it.getColumnIndex(ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME)
                val numIdx = it.getColumnIndex(ContactsContract.CommonDataKinds.Phone.NUMBER)
                while (it.moveToNext()) {
                    val displayName = it.getString(nameIdx)?.trim() ?: continue
                    val number = it.getString(numIdx)?.trim() ?: continue
                    val lower = displayName.lowercase(Locale.ROOT)
                    val score = when {
                        lower == queryLower -> 100
                        lower.startsWith(queryLower) -> 85
                        lower.contains(queryLower) -> 70
                        queryLatin.length >= 2 && lower == queryLatin -> 80
                        queryLatin.length >= 2 && lower.startsWith(queryLatin) -> 65
                        queryLatin.length >= 3 && lower.contains(queryLatin) -> 55
                        else -> 0
                    }
                    if (score > bestScore) {
                        bestScore = score
                        bestMatch = displayName to number
                    }
                }
            }
        } catch (_: Exception) {
        }
        return bestMatch
    }

    private fun placeDirectCall(context: Context, number: String, label: String): String {
        return try {
            val callIntent = Intent(Intent.ACTION_CALL).apply {
                data = Uri.parse("tel:${Uri.encode(number)}")
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(callIntent)
            "$label-কে কল করা হচ্ছে..."
        } catch (_: Exception) {
            "কল চালু করা যায়নি"
        }
    }

    private fun transliterateBanglaApprox(input: String): String {
        val map = mapOf(
            'অ' to "o", 'আ' to "a", 'ই' to "i", 'ঈ' to "i", 'উ' to "u", 'ঊ' to "u",
            'এ' to "e", 'ঐ' to "oi", 'ও' to "o", 'ঔ' to "ou",
            'ক' to "k", 'খ' to "kh", 'গ' to "g", 'ঘ' to "gh", 'ঙ' to "ng",
            'চ' to "ch", 'ছ' to "ch", 'জ' to "j", 'ঝ' to "jh", 'ঞ' to "n",
            'ট' to "t", 'ঠ' to "th", 'ড' to "d", 'ঢ' to "dh", 'ণ' to "n",
            'ত' to "t", 'থ' to "th", 'দ' to "d", 'ধ' to "dh", 'ন' to "n",
            'প' to "p", 'ফ' to "f", 'ব' to "b", 'ভ' to "bh", 'ম' to "m",
            'য' to "j", 'র' to "r", 'ল' to "l", 'শ' to "sh", 'ষ' to "sh",
            'স' to "s", 'হ' to "h", 'ড়' to "r", 'ঢ়' to "r", 'য়' to "y",
            'া' to "a", 'ি' to "i", 'ী' to "i", 'ু' to "u", 'ূ' to "u",
            'ে' to "e", 'ৈ' to "oi", 'ো' to "o", 'ৌ' to "ou", '্' to "",
            'ং' to "ng", 'ঃ' to "h", 'ঁ' to ""
        )
        return input.map { ch -> map[ch] ?: ch.toString() }.joinToString("")
    }
}
