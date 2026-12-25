package com.example.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable

private val QuickAssistDarkScheme = darkColorScheme(
    primary = BrandCyan,
    onPrimary = ObsidianBg,
    primaryContainer = BrandCyanDim,
    onPrimaryContainer = BrandCyan,
    secondary = BrandSky,
    onSecondary = ObsidianBg,
    secondaryContainer = BrandSkyDim,
    onSecondaryContainer = TextPrimary,
    tertiary = BrandEmerald,
    onTertiary = ObsidianBg,
    background = ObsidianBg,
    onBackground = TextPrimary,
    surface = ObsidianSurface,
    onSurface = TextPrimary,
    surfaceVariant = ObsidianCard,
    onSurfaceVariant = TextSecondary,
    outline = ObsidianCardBorder,
    error = BrandRose,
    onError = TextPrimary
)

@Composable
fun BanglaQuickAssistTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = QuickAssistDarkScheme,
        typography = Typography,
        content = content
    )
}
