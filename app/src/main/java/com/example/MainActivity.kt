package com.example

import android.annotation.SuppressLint
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AccessibilityNew
import androidx.compose.material.icons.rounded.BatterySaver
import androidx.compose.material.icons.rounded.Call
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material.icons.rounded.FlashlightOn
import androidx.compose.material.icons.rounded.Home
import androidx.compose.material.icons.rounded.Layers
import androidx.compose.material.icons.rounded.Mic
import androidx.compose.material.icons.rounded.PhoneInTalk
import androidx.compose.material.icons.rounded.Screenshot
import androidx.compose.material.icons.rounded.TouchApp
import androidx.compose.material.icons.rounded.Translate
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.ui.theme.BanglaQuickAssistTheme
import com.example.ui.theme.BrandAmber
import com.example.ui.theme.BrandAmberDim
import com.example.ui.theme.BrandCyan
import com.example.ui.theme.BrandCyanDim
import com.example.ui.theme.BrandEmerald
import com.example.ui.theme.BrandEmeraldDim
import com.example.ui.theme.BrandSky
import com.example.ui.theme.BrandSkyDim
import com.example.ui.theme.ObsidianBg
import com.example.ui.theme.ObsidianCard
import com.example.ui.theme.ObsidianCardBorder
import com.example.ui.theme.ObsidianSurface
import com.example.ui.theme.TextMuted
import com.example.ui.theme.TextPrimary
import com.example.ui.theme.TextSecondary

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        AppState.setFloatingPillEnabled(PrefsHelper.isFloatingPillEnabled(this))
        InstantShortcutManager.refreshAppIndex(this)

        setContent {
            BanglaQuickAssistTheme {
                Scaffold(
                    modifier = Modifier.fillMaxSize(),
                    containerColor = ObsidianBg,
                    contentWindowInsets = WindowInsets.safeDrawing
                ) { innerPadding ->
                    DashboardScreen(modifier = Modifier.padding(innerPadding))
                }
            }
        }
    }
}

@SuppressLint("BatteryLife")
@Composable
private fun DashboardScreen(modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current

    var status by remember { mutableStateOf(PermissionHelper.readSetupStatus(context)) }
    val isListening by AppState.isListening.collectAsStateWithLifecycle()
    val recognizedText by AppState.recognizedText.collectAsStateWithLifecycle()
    val lastFeedback by AppState.lastCommandFeedback.collectAsStateWithLifecycle()
    val pillEnabled by AppState.floatingPillEnabled.collectAsStateWithLifecycle()

    val permissionsLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestMultiplePermissions()
    ) {
        status = PermissionHelper.readSetupStatus(context)
        QuickAccessibilityService.instance?.ensureCallMonitorRegistered()
        if (!status.micAndCallGranted) {
            Toast.makeText(
                context,
                "সব সুবিধা পেতে মাইক ও কল পারমিশন Allow করুন",
                Toast.LENGTH_SHORT
            ).show()
        }
    }

    DisposableEffect(lifecycleOwner, context) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                status = PermissionHelper.readSetupStatus(context)
                QuickAccessibilityService.instance?.syncFloatingPillState()
                QuickAccessibilityService.instance?.ensureCallMonitorRegistered()
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    Box(
        modifier = modifier
            .fillMaxSize()
            .drawBehind {
                drawCircle(
                    brush = Brush.radialGradient(
                        colors = listOf(Color(0x2800E5C0), Color.Transparent),
                        center = Offset(size.width * 0.15f, size.height * 0.05f),
                        radius = size.width * 0.75f
                    ),
                    radius = size.width * 0.75f,
                    center = Offset(size.width * 0.15f, size.height * 0.05f)
                )
                drawCircle(
                    brush = Brush.radialGradient(
                        colors = listOf(Color(0x224DA3FF), Color.Transparent),
                        center = Offset(size.width * 0.9f, size.height * 0.18f),
                        radius = size.width * 0.7f
                    ),
                    radius = size.width * 0.7f,
                    center = Offset(size.width * 0.9f, size.height * 0.18f)
                )
            }
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .widthIn(max = 600.dp)
                .align(Alignment.TopCenter)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp)
                .navigationBarsPadding(),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            Spacer(modifier = Modifier.height(6.dp))

            HeaderBanner(completedCount = status.completedCount)

            SectionTitle(
                text = "প্রয়োজনীয় ৫টি সেটআপ",
                trailing = if (status.completedCount == 5) "সব প্রস্তুত" else "${status.completedCount}/৫ সম্পন্ন"
            )

            // Setup 1: Accessibility + Navigation Bar Button
            SetupStepCard(
                icon = Icons.Rounded.AccessibilityNew,
                title = "১. Accessibility ও ন্যাভিগেশন বাটন চালু করুন",
                subtitle = "১-ট্যাপ স্ক্রিনশট, ন্যাভিগেশন বাটন ও স্ক্রিনশট কমান্ডের জন্য",
                isDone = status.accessibilityEnabled,
                testTag = "setup_accessibility_card",
                onClick = {
                    safeStartActivity(context, Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
                }
            )

            // Setup 2: Default Digital Assistant (Home button hold)
            SetupStepCard(
                icon = Icons.Rounded.Home,
                title = "২. হোম বাটনে সেট করুন (Default Digital Assistant)",
                subtitle = "আগে OriginOS সেটিংস থেকে BlueLM Home shortcut বন্ধ করুন",
                isDone = status.defaultAssistantEnabled,
                testTag = "setup_assistant_card",
                onClick = {
                    val primary = Intent(Settings.ACTION_VOICE_INPUT_SETTINGS)
                    val fallback = Intent(Settings.ACTION_MANAGE_DEFAULT_APPS_SETTINGS)
                    if (!safeStartActivity(context, primary)) {
                        safeStartActivity(context, fallback)
                    }
                }
            )

            // Setup 3: Display Over Other Apps Overlay
            SetupStepCard(
                icon = Icons.Rounded.Layers,
                title = "৩. স্ক্রিন ওভারলে পারমিশন দিন",
                subtitle = "স্ক্রিনের ওপর বাংলা অনুবাদ ও ভাসমান বাটন দেখাতে",
                isDone = status.overlayGranted,
                testTag = "setup_overlay_card",
                onClick = {
                    val intent = Intent(
                        Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                        Uri.parse("package:${context.packageName}")
                    )
                    if (!safeStartActivity(context, intent)) {
                        safeStartActivity(context, Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION))
                    }
                }
            )

            // Setup 4: Mic, Phone State, Answer Call, Direct Dial, Contacts
            SetupStepCard(
                icon = Icons.Rounded.PhoneInTalk,
                title = "৪. মাইক ও কল রিসিভ পারমিশন দিন",
                subtitle = "ভয়েস কমান্ড, কল ধরা/কাটা ও নাম বলে কল করার জন্য",
                isDone = status.micAndCallGranted,
                testTag = "setup_mic_call_card",
                onClick = {
                    permissionsLauncher.launch(PermissionHelper.runtimePermissions)
                }
            )

            // Setup 5: Ignore Battery Optimization (OriginOS)
            SetupStepCard(
                icon = Icons.Rounded.BatterySaver,
                title = "৫. ব্যাটারি কিলার বন্ধ করুন (OriginOS)",
                subtitle = "ব্যাকগ্রাউন্ডে অ্যাপ বন্ধ হওয়া ঠেকাতে Unrestricted সেট করুন",
                isDone = status.batteryIgnored,
                testTag = "setup_battery_card",
                onClick = {
                    val intent = Intent(
                        Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
                        Uri.parse("package:${context.packageName}")
                    )
                    if (!safeStartActivity(context, intent)) {
                        safeStartActivity(
                            context,
                            Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)
                        )
                    }
                }
            )

            SectionTitle(text = "কুইক কন্ট্রোল ও পরীক্ষা")

            QuickControlsCard(
                floatingEnabled = pillEnabled,
                isListening = isListening,
                recognizedText = recognizedText,
                lastFeedback = lastFeedback,
                onToggleFloating = { checked ->
                    if (checked && !PermissionHelper.isOverlayGranted(context)) {
                        Toast.makeText(
                            context,
                            "ভাসমান বাটনের জন্য আগে ৩ নম্বর ওভারলে পারমিশন দিন",
                            Toast.LENGTH_SHORT
                        ).show()
                        val intent = Intent(
                            Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                            Uri.parse("package:${context.packageName}")
                        )
                        safeStartActivity(context, intent)
                        return@QuickControlsCard
                    }
                    PrefsHelper.setFloatingPillEnabled(context, checked)
                    status = PermissionHelper.readSetupStatus(context)
                    val service = QuickAccessibilityService.instance
                    if (service != null) {
                        service.syncFloatingPillState()
                    } else if (checked) {
                        Toast.makeText(
                            context,
                            "ভাসমান বাটন দেখাতে ১ নম্বর Accessibility চালু করুন",
                            Toast.LENGTH_SHORT
                        ).show()
                    }
                },
                onTestTranslate = {
                    ScreenTranslateController.startScreenTranslate(context)
                },
                onStartVoiceShortcut = {
                    if (!PermissionHelper.hasMicPermission(context)) {
                        permissionsLauncher.launch(PermissionHelper.runtimePermissions)
                    } else {
                        InstantShortcutManager.startGeneralVoiceCommand(
                            context = context,
                            showFloatingOverlay = false
                        )
                    }
                }
            )

            SectionTitle(text = "তাৎক্ষণিক বাংলা ভয়েস কমান্ড")

            VoiceCommandsReferenceCard()

            Spacer(modifier = Modifier.height(16.dp))
        }
    }
}

@Composable
private fun HeaderBanner(completedCount: Int) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(24.dp),
        color = ObsidianSurface,
        border = androidx.compose.foundation.BorderStroke(
            width = 1.dp,
            brush = Brush.linearGradient(
                colors = listOf(Color(0x8000E5C0), Color(0x404DA3FF))
            )
        )
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 16.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Image(
                painter = painterResource(id = R.drawable.ic_app_logo),
                contentDescription = "Bangla Quick Assist লোগো",
                modifier = Modifier
                    .size(52.dp)
                    .clip(RoundedCornerShape(14.dp))
            )
            Spacer(modifier = Modifier.width(14.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = "Bangla Quick Assist",
                    style = MaterialTheme.typography.headlineSmall,
                    color = TextPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Spacer(modifier = Modifier.height(2.dp))
                Text(
                    text = "iQOO OriginOS • ১-ট্যাপ বাংলা অনুবাদ ও শর্টকাট",
                    style = MaterialTheme.typography.bodySmall,
                    color = TextSecondary,
                    maxLines = 2
                )
            }
            Spacer(modifier = Modifier.width(8.dp))
            Surface(
                shape = RoundedCornerShape(16.dp),
                color = if (completedCount == 5) BrandEmeraldDim else BrandCyanDim
            ) {
                Text(
                    text = "$completedCount/5",
                    style = MaterialTheme.typography.labelMedium,
                    color = if (completedCount == 5) BrandEmerald else BrandCyan,
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp)
                )
            }
        }
    }
}

@Composable
private fun SectionTitle(text: String, trailing: String? = null) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = 4.dp, start = 2.dp, end = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Text(
            text = text,
            style = MaterialTheme.typography.titleMedium,
            color = TextPrimary
        )
        if (trailing != null) {
            Text(
                text = trailing,
                style = MaterialTheme.typography.labelMedium,
                color = BrandCyan
            )
        }
    }
}

@Composable
private fun SetupStepCard(
    icon: ImageVector,
    title: String,
    subtitle: String,
    isDone: Boolean,
    testTag: String,
    onClick: () -> Unit
) {
    val borderColor by animateColorAsState(
        targetValue = if (isDone) Color(0x6610B981) else ObsidianCardBorder,
        label = "setup_border"
    )
    val iconTint = if (isDone) BrandEmerald else BrandCyan
    val iconBg = if (isDone) BrandEmeraldDim else BrandCyanDim

    Card(
        modifier = Modifier
            .fillMaxWidth()
            .testTag(testTag)
            .clip(RoundedCornerShape(18.dp))
            .border(1.dp, borderColor, RoundedCornerShape(18.dp))
            .clickable(onClick = onClick),
        colors = CardDefaults.cardColors(containerColor = ObsidianCard),
        shape = RoundedCornerShape(18.dp)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 14.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box(
                modifier = Modifier
                    .size(44.dp)
                    .clip(RoundedCornerShape(12.dp))
                    .background(iconBg),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = icon,
                    contentDescription = title,
                    tint = iconTint,
                    modifier = Modifier.size(22.dp)
                )
            }
            Spacer(modifier = Modifier.width(12.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleMedium.copy(fontSize = 14.sp),
                    color = TextPrimary
                )
                Spacer(modifier = Modifier.height(2.dp))
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = TextSecondary
                )
            }
            Spacer(modifier = Modifier.width(8.dp))
            if (isDone) {
                Surface(
                    shape = RoundedCornerShape(50),
                    color = BrandEmeraldDim
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.CheckCircle,
                            contentDescription = "চালু আছে",
                            tint = BrandEmerald,
                            modifier = Modifier.size(14.dp)
                        )
                        Spacer(modifier = Modifier.width(4.dp))
                        Text(
                            text = "চালু আছে",
                            style = MaterialTheme.typography.labelMedium.copy(fontSize = 11.sp),
                            color = BrandEmerald
                        )
                    }
                }
            } else {
                Surface(
                    shape = RoundedCornerShape(50),
                    color = BrandAmberDim
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "চালু করুন",
                            style = MaterialTheme.typography.labelMedium.copy(fontSize = 11.sp),
                            color = BrandAmber
                        )
                        Icon(
                            imageVector = Icons.Rounded.ChevronRight,
                            contentDescription = null,
                            tint = BrandAmber,
                            modifier = Modifier.size(15.dp)
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun QuickControlsCard(
    floatingEnabled: Boolean,
    isListening: Boolean,
    recognizedText: String,
    lastFeedback: String,
    onToggleFloating: (Boolean) -> Unit,
    onTestTranslate: () -> Unit,
    onStartVoiceShortcut: () -> Unit
) {
    Card(
        modifier = Modifier
            .fillMaxWidth()
            .border(1.dp, ObsidianCardBorder, RoundedCornerShape(20.dp)),
        colors = CardDefaults.cardColors(containerColor = ObsidianCard),
        shape = RoundedCornerShape(20.dp)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable { onToggleFloating(!floatingEnabled) }
                    .padding(vertical = 2.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Box(
                    modifier = Modifier
                        .size(40.dp)
                        .clip(CircleShape)
                        .background(BrandSkyDim),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = Icons.Rounded.TouchApp,
                        contentDescription = null,
                        tint = BrandSky,
                        modifier = Modifier.size(20.dp)
                    )
                }
                Spacer(modifier = Modifier.width(12.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "ভাসমান কুইক বাটন (ট্রান্সলেট + মাইক)",
                        style = MaterialTheme.typography.titleMedium.copy(fontSize = 14.sp),
                        color = TextPrimary
                    )
                    Text(
                        text = "যেকোনো অ্যাপের পাশে ড্র্যাগযোগ্য ছোট বাটন রাখুন",
                        style = MaterialTheme.typography.bodySmall,
                        color = TextSecondary
                    )
                }
                Switch(
                    checked = floatingEnabled,
                    onCheckedChange = onToggleFloating,
                    modifier = Modifier.testTag("floating_pill_switch"),
                    colors = SwitchDefaults.colors(
                        checkedThumbColor = ObsidianBg,
                        checkedTrackColor = BrandCyan,
                        uncheckedThumbColor = TextSecondary,
                        uncheckedTrackColor = ObsidianBg
                    )
                )
            }

            HorizontalDivider(color = ObsidianCardBorder, thickness = 1.dp)

            // Big Button 1: Screen Translate Test
            Button(
                onClick = onTestTranslate,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(54.dp)
                    .testTag("test_screen_translate_button"),
                shape = RoundedCornerShape(16.dp),
                colors = ButtonDefaults.buttonColors(
                    containerColor = BrandCyan,
                    contentColor = ObsidianBg
                ),
                contentPadding = PaddingValues(horizontal = 16.dp)
            ) {
                Icon(
                    imageVector = Icons.Rounded.Translate,
                    contentDescription = null,
                    modifier = Modifier.size(22.dp)
                )
                Spacer(modifier = Modifier.width(10.dp))
                Text(
                    text = "এখনই স্ক্রিন ট্রান্সলেট পরীক্ষা করুন",
                    fontSize = 15.sp,
                    fontWeight = FontWeight.Bold
                )
            }

            // Big Button 2: Instant Voice Shortcut
            Button(
                onClick = onStartVoiceShortcut,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(54.dp)
                    .testTag("voice_shortcut_button"),
                shape = RoundedCornerShape(16.dp),
                colors = ButtonDefaults.buttonColors(
                    containerColor = if (isListening) BrandEmerald else BrandSkyDim,
                    contentColor = if (isListening) ObsidianBg else TextPrimary
                ),
                border = androidx.compose.foundation.BorderStroke(
                    width = 1.dp,
                    color = if (isListening) BrandEmerald else BrandSky
                ),
                contentPadding = PaddingValues(horizontal = 16.dp)
            ) {
                Icon(
                    imageVector = Icons.Rounded.Mic,
                    contentDescription = null,
                    modifier = Modifier.size(22.dp)
                )
                Spacer(modifier = Modifier.width(10.dp))
                Text(
                    text = if (isListening) "শুনছি... বাংলায় বলুন" else "ভয়েস শর্টকাট বলুন",
                    fontSize = 15.sp,
                    fontWeight = FontWeight.Bold
                )
            }

            // Live recognized speech / feedback strip
            if (recognizedText.isNotBlank() || lastFeedback.isNotBlank()) {
                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(14.dp),
                    color = ObsidianSurface,
                    border = androidx.compose.foundation.BorderStroke(1.dp, ObsidianCardBorder)
                ) {
                    Column(
                        modifier = Modifier.padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        if (recognizedText.isNotBlank()) {
                            Text(
                                text = "শোনা গেছে: \"$recognizedText\"",
                                style = MaterialTheme.typography.bodyMedium,
                                color = BrandCyan
                            )
                        }
                        if (lastFeedback.isNotBlank()) {
                            Text(
                                text = lastFeedback,
                                style = MaterialTheme.typography.bodySmall,
                                color = TextSecondary
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun VoiceCommandsReferenceCard() {
    Card(
        modifier = Modifier
            .fillMaxWidth()
            .border(1.dp, ObsidianCardBorder, RoundedCornerShape(20.dp)),
        colors = CardDefaults.cardColors(containerColor = ObsidianCard),
        shape = RoundedCornerShape(20.dp)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            CommandRow(
                icon = Icons.Rounded.TouchApp,
                command = "ইউটিউব / টেলিগ্রাম / হোয়াটসঅ্যাপ খোলো",
                result = "ইনস্ট্যান্ট অ্যাপ চালু হবে"
            )
            HorizontalDivider(color = ObsidianCardBorder.copy(alpha = 0.6f))
            CommandRow(
                icon = Icons.Rounded.FlashlightOn,
                command = "লাইট জ্বালাও • লাইট বন্ধ করো",
                result = "ফ্ল্যাশলাইট অন / অফ"
            )
            HorizontalDivider(color = ObsidianCardBorder.copy(alpha = 0.6f))
            CommandRow(
                icon = Icons.Rounded.Screenshot,
                command = "স্ক্রিনশট দাও / স্ক্রিনশট নাও",
                result = "গ্যালারিতে স্ক্রিনশট সেভ"
            )
            HorizontalDivider(color = ObsidianCardBorder.copy(alpha = 0.6f))
            CommandRow(
                icon = Icons.Rounded.Translate,
                command = "ট্রান্সলেট করো • বাংলা করো",
                result = "পুরো স্ক্রিন বাংলা অনুবাদ"
            )
            HorizontalDivider(color = ObsidianCardBorder.copy(alpha = 0.6f))
            CommandRow(
                icon = Icons.Rounded.Call,
                command = "কল ধরো / রিসিভ করো • কল কাটো",
                result = "কল এলে হ্যান্ডস-ফ্রি রিসিভ / কাট"
            )
            HorizontalDivider(color = ObsidianCardBorder.copy(alpha = 0.6f))
            CommandRow(
                icon = Icons.Rounded.PhoneInTalk,
                command = "\"রহিমকে কল করো\" / \"০১৭... নম্বরে কল করো\"",
                result = "সরাসরি আউটগোয়িং কল ডায়াল"
            )
        }
    }
}

@Composable
private fun CommandRow(
    icon: ImageVector,
    command: String,
    result: String
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = BrandCyan,
            modifier = Modifier.size(18.dp)
        )
        Spacer(modifier = Modifier.width(10.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = command,
                style = MaterialTheme.typography.bodyMedium.copy(
                    fontSize = 13.sp,
                    fontWeight = FontWeight.Medium
                ),
                color = TextPrimary
            )
            Text(
                text = result,
                style = MaterialTheme.typography.bodySmall.copy(fontSize = 11.5.sp),
                color = TextMuted
            )
        }
    }
}

private fun safeStartActivity(context: android.content.Context, intent: Intent): Boolean {
    return try {
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        context.startActivity(intent)
        true
    } catch (_: Exception) {
        false
    }
}
