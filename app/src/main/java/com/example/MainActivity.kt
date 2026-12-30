package com.example

import android.annotation.SuppressLint
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.BorderStroke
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
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material.icons.rounded.Home
import androidx.compose.material.icons.rounded.Layers
import androidx.compose.material.icons.rounded.Translate
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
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
import androidx.compose.ui.draw.alpha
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
import com.example.ui.theme.ObsidianBg
import com.example.ui.theme.ObsidianCard
import com.example.ui.theme.ObsidianCardBorder
import com.example.ui.theme.ObsidianSurface
import com.example.ui.theme.TextPrimary
import com.example.ui.theme.TextSecondary
import kotlin.math.roundToInt

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        AppState.loadFromPrefs(this)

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
    val edgeDotEnabled by AppState.edgeDotEnabled.collectAsStateWithLifecycle()
    val dotSizeDp by AppState.dotSizeDp.collectAsStateWithLifecycle()
    val dotOpacity by AppState.dotOpacity.collectAsStateWithLifecycle()
    val defaultLang by AppState.defaultTargetLang.collectAsStateWithLifecycle()
    val dotTapAction by AppState.dotTapAction.collectAsStateWithLifecycle()
    val dotLongPressAction by AppState.dotLongPressAction.collectAsStateWithLifecycle()

    DisposableEffect(lifecycleOwner, context) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                status = PermissionHelper.readSetupStatus(context)
                if (PrefsHelper.isEdgeDotEnabled(context)) {
                    QuickAccessibilityService.instance?.syncEdgeDotState()
                } else {
                    FloatingDotManager.hide()
                }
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
                        colors = listOf(Color(0x204DA3FF), Color.Transparent),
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

            // 1. Setup Status Card
            SectionTitle(
                text = "সেটআপ স্ট্যাটাস",
                trailing = if (status.completedCount == 4) "সব প্রস্তুত" else "${status.completedCount}/4"
            )

            SetupStatusCard(
                status = status,
                onOpenAccessibility = {
                    safeStartActivity(context, Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
                },
                onOpenOverlay = {
                    val intent = Intent(
                        Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                        Uri.parse("package:${context.packageName}")
                    )
                    if (!safeStartActivity(context, intent)) {
                        safeStartActivity(context, Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION))
                    }
                },
                onOpenAssistant = {
                    val primary = Intent(Settings.ACTION_VOICE_INPUT_SETTINGS)
                    val fallback = Intent(Settings.ACTION_MANAGE_DEFAULT_APPS_SETTINGS)
                    if (!safeStartActivity(context, primary)) {
                        safeStartActivity(context, fallback)
                    }
                },
                onOpenBattery = {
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

            // 2. Translation Language & Edge Dot Customization Card
            SectionTitle(text = "অনুবাদ ভাষা ও ভাসমান বিন্দু সেটিংস")

            LanguageAndDotSettingsCard(
                defaultLang = defaultLang,
                edgeDotEnabled = edgeDotEnabled,
                dotSizeDp = dotSizeDp,
                dotOpacity = dotOpacity,
                dotTapAction = dotTapAction,
                dotLongPressAction = dotLongPressAction,
                onSelectLang = { lang ->
                    PrefsHelper.setDefaultTargetLang(context, lang)
                },
                onSelectTapAction = { action ->
                    PrefsHelper.setDotTapAction(context, action)
                },
                onSelectLongPressAction = { action ->
                    PrefsHelper.setDotLongPressAction(context, action)
                },
                onToggleDot = { checked ->
                    if (checked && !PermissionHelper.isOverlayGranted(context)) {
                        Toast.makeText(
                            context,
                            "ভাসমান বিন্দুর জন্য আগে স্ক্রিন ওভারলে পারমিশন দিন",
                            Toast.LENGTH_SHORT
                        ).show()
                        val intent = Intent(
                            Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                            Uri.parse("package:${context.packageName}")
                        )
                        safeStartActivity(context, intent)
                        return@LanguageAndDotSettingsCard
                    }
                    PrefsHelper.setEdgeDotEnabled(context, checked)
                    val service = QuickAccessibilityService.instance
                    if (!checked) {
                        FloatingDotManager.hide()
                    } else if (service != null) {
                        service.syncEdgeDotState()
                    } else {
                        Toast.makeText(
                            context,
                            "বিন্দু দেখাতে Accessibility সার্ভিস চালু করুন",
                            Toast.LENGTH_SHORT
                        ).show()
                    }
                },
                onDotSizeChange = { newSize ->
                    PrefsHelper.setDotSizeDp(context, newSize)
                    QuickAccessibilityService.instance?.updateEdgeDotAppearance()
                },
                onDotOpacityChange = { newOpacity ->
                    PrefsHelper.setDotOpacity(context, newOpacity)
                    QuickAccessibilityService.instance?.updateEdgeDotAppearance()
                }
            )

            // 3. Test Button
            Button(
                onClick = { ScreenTranslateController.startScreenTranslate(context) },
                modifier = Modifier
                    .fillMaxWidth()
                    .height(56.dp)
                    .testTag("test_screen_translate_button"),
                shape = RoundedCornerShape(18.dp),
                colors = ButtonDefaults.buttonColors(
                    containerColor = BrandCyan,
                    contentColor = ObsidianBg
                ),
                contentPadding = PaddingValues(horizontal = 20.dp)
            ) {
                Icon(
                    imageVector = Icons.Rounded.Translate,
                    contentDescription = null,
                    modifier = Modifier.size(22.dp)
                )
                Spacer(modifier = Modifier.width(10.dp))
                Text(
                    text = "এখনই স্ক্রিন ট্রান্সলেট পরীক্ষা করুন",
                    fontSize = 15.5.sp,
                    fontWeight = FontWeight.Bold
                )
            }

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
        border = BorderStroke(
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
                    .size(50.dp)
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
                    text = "বাংলা ⇄ English • Lens • ঘোলা স্ক্যান",
                    style = MaterialTheme.typography.bodySmall,
                    color = TextSecondary,
                    maxLines = 1
                )
            }
            Spacer(modifier = Modifier.width(8.dp))
            Surface(
                shape = RoundedCornerShape(14.dp),
                color = if (completedCount == 4) BrandEmeraldDim else BrandCyanDim
            ) {
                Text(
                    text = "$completedCount/4",
                    style = MaterialTheme.typography.labelMedium,
                    color = if (completedCount == 4) BrandEmerald else BrandCyan,
                    modifier = Modifier.padding(horizontal = 11.dp, vertical = 7.dp)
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
private fun SetupStatusCard(
    status: SetupStatus,
    onOpenAccessibility: () -> Unit,
    onOpenOverlay: () -> Unit,
    onOpenAssistant: () -> Unit,
    onOpenBattery: () -> Unit
) {
    Card(
        modifier = Modifier
            .fillMaxWidth()
            .border(1.dp, ObsidianCardBorder, RoundedCornerShape(20.dp)),
        colors = CardDefaults.cardColors(containerColor = ObsidianCard),
        shape = RoundedCornerShape(20.dp)
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            SetupRow(
                icon = Icons.Rounded.AccessibilityNew,
                title = "Accessibility Service",
                subtitle = "স্ক্রিন রিডিং ও ১-ট্যাপ স্ক্রিনশট ক্যাপচার",
                isDone = status.accessibilityEnabled,
                testTag = "setup_accessibility_row",
                onClick = onOpenAccessibility
            )
            HorizontalDivider(color = ObsidianCardBorder.copy(alpha = 0.7f))
            SetupRow(
                icon = Icons.Rounded.Layers,
                title = "Screen Overlay Permission",
                subtitle = "ভাসমান বিন্দু ও অনুবাদ ওভারলে দেখাতে",
                isDone = status.overlayGranted,
                testTag = "setup_overlay_row",
                onClick = onOpenOverlay
            )
            HorizontalDivider(color = ObsidianCardBorder.copy(alpha = 0.7f))
            SetupRow(
                icon = Icons.Rounded.Home,
                title = "Default Digital Assistant (ঐচ্ছিক)",
                subtitle = "হোম বাটন চেপে ধরে অনুবাদ চালু করতে",
                isDone = status.defaultAssistantEnabled,
                testTag = "setup_assistant_row",
                onClick = onOpenAssistant
            )
            HorizontalDivider(color = ObsidianCardBorder.copy(alpha = 0.7f))
            SetupRow(
                icon = Icons.Rounded.BatterySaver,
                title = "Ignore Battery Optimizations (OriginOS)",
                subtitle = "ব্যাকগ্রাউন্ডে অ্যাপ বন্ধ হওয়া ঠেকাতে",
                isDone = status.batteryIgnored,
                testTag = "setup_battery_row",
                onClick = onOpenBattery
            )
        }
    }
}

@Composable
private fun SetupRow(
    icon: ImageVector,
    title: String,
    subtitle: String,
    isDone: Boolean,
    testTag: String,
    onClick: () -> Unit
) {
    val tint by animateColorAsState(
        targetValue = if (isDone) BrandEmerald else BrandCyan,
        label = "row_tint"
    )
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .testTag(testTag)
            .clickable(onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 13.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(
            modifier = Modifier
                .size(40.dp)
                .clip(RoundedCornerShape(11.dp))
                .background(if (isDone) BrandEmeraldDim else BrandCyanDim),
            contentAlignment = Alignment.Center
        ) {
            Icon(
                imageVector = icon,
                contentDescription = title,
                tint = tint,
                modifier = Modifier.size(21.dp)
            )
        }
        Spacer(modifier = Modifier.width(12.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleMedium.copy(fontSize = 13.5.sp),
                color = TextPrimary
            )
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = TextSecondary
            )
        }
        Spacer(modifier = Modifier.width(8.dp))
        if (isDone) {
            Surface(shape = RoundedCornerShape(50), color = BrandEmeraldDim) {
                Row(
                    modifier = Modifier.padding(horizontal = 9.dp, vertical = 5.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(
                        imageVector = Icons.Rounded.CheckCircle,
                        contentDescription = "চালু আছে",
                        tint = BrandEmerald,
                        modifier = Modifier.size(13.dp)
                    )
                    Spacer(modifier = Modifier.width(4.dp))
                    Text(
                        text = "চালু আছে",
                        style = MaterialTheme.typography.labelMedium.copy(fontSize = 10.5.sp),
                        color = BrandEmerald
                    )
                }
            }
        } else {
            Surface(shape = RoundedCornerShape(50), color = BrandAmberDim) {
                Row(
                    modifier = Modifier.padding(horizontal = 9.dp, vertical = 5.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "সেট করুন",
                        style = MaterialTheme.typography.labelMedium.copy(fontSize = 10.5.sp),
                        color = BrandAmber
                    )
                    Icon(
                        imageVector = Icons.Rounded.ChevronRight,
                        contentDescription = null,
                        tint = BrandAmber,
                        modifier = Modifier.size(14.dp)
                    )
                }
            }
        }
    }
}

@Composable
private fun LanguageAndDotSettingsCard(
    defaultLang: String,
    edgeDotEnabled: Boolean,
    dotSizeDp: Int,
    dotOpacity: Float,
    dotTapAction: String,
    dotLongPressAction: String,
    onSelectLang: (String) -> Unit,
    onSelectTapAction: (String) -> Unit,
    onSelectLongPressAction: (String) -> Unit,
    onToggleDot: (Boolean) -> Unit,
    onDotSizeChange: (Int) -> Unit,
    onDotOpacityChange: (Float) -> Unit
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
            // Segmented Default Translation Language Selector
            Text(
                text = "ডিফল্ট অনুবাদ ভাষা:",
                style = MaterialTheme.typography.titleMedium.copy(fontSize = 13.5.sp),
                color = TextPrimary
            )
            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(16.dp),
                color = ObsidianBg,
                border = BorderStroke(1.dp, ObsidianCardBorder)
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(4.dp),
                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    LanguageSegmentOption(
                        label = "বাংলা (Bangla)",
                        selected = defaultLang == LANG_BANGLA,
                        activeColor = BrandCyan,
                        modifier = Modifier
                            .weight(1f)
                            .testTag("lang_bangla_option"),
                        onClick = { onSelectLang(LANG_BANGLA) }
                    )
                    LanguageSegmentOption(
                        label = "ইংরেজি (English)",
                        selected = defaultLang == LANG_ENGLISH,
                        activeColor = BrandSky,
                        modifier = Modifier
                            .weight(1f)
                            .testTag("lang_english_option"),
                        onClick = { onSelectLang(LANG_ENGLISH) }
                    )
                }
            }

            HorizontalDivider(color = ObsidianCardBorder.copy(alpha = 0.7f))

            // Edge Dot Toggle + Live Preview
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable { onToggleDot(!edgeDotEnabled) },
                verticalAlignment = Alignment.CenterVertically
            ) {
                // Live Edge Dot Preview inside subtle badge
                Box(
                    modifier = Modifier
                        .size(40.dp)
                        .clip(RoundedCornerShape(12.dp))
                        .background(ObsidianBg)
                        .border(1.dp, ObsidianCardBorder, RoundedCornerShape(12.dp)),
                    contentAlignment = Alignment.Center
                ) {
                    Box(
                        modifier = Modifier
                            .size(dotSizeDp.dp)
                            .alpha(dotOpacity)
                            .clip(CircleShape)
                            .background(Color(0xE67FFFE8))
                            .border(1.2.dp, Color.White, CircleShape)
                    )
                }
                Spacer(modifier = Modifier.width(12.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "ভাসমান ট্রান্সলেট বিন্দু চালু রাখুন",
                        style = MaterialTheme.typography.titleMedium.copy(fontSize = 14.sp),
                        color = TextPrimary
                    )
                    Text(
                        text = "২ সেকেন্ড পরে অস্পষ্ট হয়ে কিনারায় মিশে থাকে",
                        style = MaterialTheme.typography.bodySmall,
                        color = TextSecondary
                    )
                }
                Switch(
                    checked = edgeDotEnabled,
                    onCheckedChange = onToggleDot,
                    modifier = Modifier.testTag("edge_dot_switch"),
                    colors = SwitchDefaults.colors(
                        checkedThumbColor = ObsidianBg,
                        checkedTrackColor = BrandCyan,
                        uncheckedThumbColor = TextSecondary,
                        uncheckedTrackColor = ObsidianBg
                    )
                )
            }

            // Slider 1: Dot Size (8dp - 24dp)
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text(
                        text = "বিন্দুর আকার (8dp - 24dp)",
                        style = MaterialTheme.typography.bodyMedium,
                        color = TextPrimary
                    )
                    Text(
                        text = "${dotSizeDp}dp",
                        style = MaterialTheme.typography.labelMedium,
                        color = BrandCyan
                    )
                }
                Slider(
                    value = dotSizeDp.toFloat(),
                    onValueChange = { onDotSizeChange(it.roundToInt()) },
                    valueRange = 8f..24f,
                    modifier = Modifier.testTag("dot_size_slider"),
                    colors = SliderDefaults.colors(
                        thumbColor = BrandCyan,
                        activeTrackColor = BrandCyan,
                        inactiveTrackColor = ObsidianBg
                    )
                )
            }

            // Slider 2: Dot Opacity (20% - 90%)
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text(
                        text = "বিন্দুর উজ্জ্বলতা / স্বচ্ছতা (20% - 90%)",
                        style = MaterialTheme.typography.bodyMedium,
                        color = TextPrimary
                    )
                    Text(
                        text = "${(dotOpacity * 100f).roundToInt()}%",
                        style = MaterialTheme.typography.labelMedium,
                        color = BrandSky
                    )
                }
                Slider(
                    value = dotOpacity,
                    onValueChange = { onDotOpacityChange(it) },
                    valueRange = 0.20f..0.90f,
                    modifier = Modifier.testTag("dot_opacity_slider"),
                    colors = SliderDefaults.colors(
                        thumbColor = BrandSky,
                        activeTrackColor = BrandSky,
                        inactiveTrackColor = ObsidianBg
                    )
                )
            }

            HorizontalDivider(color = ObsidianCardBorder.copy(alpha = 0.7f))

            // 1-Tap Action Selector
            Text(
                text = "বিন্দুতে ১-ট্যাপ করলে:",
                style = MaterialTheme.typography.titleMedium.copy(fontSize = 13.5.sp),
                color = TextPrimary
            )
            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(16.dp),
                color = ObsidianBg,
                border = BorderStroke(1.dp, ObsidianCardBorder)
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(4.dp),
                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    LanguageSegmentOption(
                        label = "স্ক্রিন অনুবাদ",
                        selected = dotTapAction == DOT_ACTION_TRANSLATE,
                        activeColor = BrandCyan,
                        modifier = Modifier
                            .weight(1f)
                            .testTag("dot_tap_translate_option"),
                        onClick = { onSelectTapAction(DOT_ACTION_TRANSLATE) }
                    )
                    LanguageSegmentOption(
                        label = "Google Lens",
                        selected = dotTapAction == DOT_ACTION_LENS,
                        activeColor = BrandSky,
                        modifier = Modifier
                            .weight(1f)
                            .testTag("dot_tap_lens_option"),
                        onClick = { onSelectTapAction(DOT_ACTION_LENS) }
                    )
                }
            }

            // Long-Press (450ms) Action Selector
            Text(
                text = "চেপে ধরলে (450ms):",
                style = MaterialTheme.typography.titleMedium.copy(fontSize = 13.5.sp),
                color = TextPrimary
            )
            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(16.dp),
                color = ObsidianBg,
                border = BorderStroke(1.dp, ObsidianCardBorder)
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(4.dp),
                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    LanguageSegmentOption(
                        label = "Google Lens",
                        selected = dotLongPressAction == DOT_ACTION_LENS,
                        activeColor = BrandSky,
                        modifier = Modifier
                            .weight(1f)
                            .testTag("dot_long_lens_option"),
                        onClick = { onSelectLongPressAction(DOT_ACTION_LENS) }
                    )
                    LanguageSegmentOption(
                        label = "স্ক্রিন অনুবাদ",
                        selected = dotLongPressAction == DOT_ACTION_TRANSLATE,
                        activeColor = BrandCyan,
                        modifier = Modifier
                            .weight(1f)
                            .testTag("dot_long_translate_option"),
                        onClick = { onSelectLongPressAction(DOT_ACTION_TRANSLATE) }
                    )
                }
            }
        }
    }
}

@Composable
private fun LanguageSegmentOption(
    label: String,
    selected: Boolean,
    activeColor: Color,
    modifier: Modifier = Modifier,
    onClick: () -> Unit
) {
    Surface(
        modifier = modifier
            .height(48.dp)
            .clip(RoundedCornerShape(12.dp))
            .clickable(onClick = onClick),
        shape = RoundedCornerShape(12.dp),
        color = if (selected) activeColor else Color.Transparent
    ) {
        Box(contentAlignment = Alignment.Center) {
            Text(
                text = label,
                fontSize = 13.5.sp,
                fontWeight = FontWeight.Bold,
                color = if (selected) ObsidianBg else TextSecondary,
                maxLines = 1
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
