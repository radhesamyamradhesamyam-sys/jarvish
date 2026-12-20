package com.example.ui.theme

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp

@Immutable
data class JarvishHudPalette(
    val isDark: Boolean,
    val background: Color,
    val surface: Color,
    val surfaceGlass: Color,
    val surfaceElevated: Color,
    val surfacePill: Color,
    val accentCyan: Color,
    val accentBlue: Color,
    val accentGlow: Color,
    val accentSoft: Color,
    val glassBorder: Color,
    val glassBorderStrong: Color,
    val divider: Color,
    val textPrimary: Color,
    val textSecondary: Color,
    val textMuted: Color,
    val assistantBubbleBg: Color,
    val userBubbleBg: Color,
    val success: Color,
    val successSoft: Color,
    val danger: Color,
    val dangerSoft: Color,
    val pillActionBg: Color,
    val pillActionContent: Color,
)

val PearlWhiteHudPalette = JarvishHudPalette(
    isDark = false,
    background = JarvishBackground,
    surface = JarvishSurfaceVariant,
    surfaceGlass = Color(0xEBF4F6F9),
    surfaceElevated = Color(0xFAFFFFFF),
    surfacePill = Color(0xF5F4F6F9),
    accentCyan = JarvishCyan,
    accentBlue = JarvishActionBlue,
    accentGlow = JarvishCyanGlow,
    accentSoft = JarvishCyanSoft,
    glassBorder = Color(0x2E00B4D8),
    glassBorderStrong = Color(0x7000B4D8),
    divider = JarvishBorderLight,
    textPrimary = JarvishTextPrimary,
    textSecondary = JarvishTextSecondary,
    textMuted = JarvishTextMuted,
    assistantBubbleBg = Color(0xD9F8FAFC),
    userBubbleBg = Color(0xFFEAF3FF),
    success = JarvishSuccessGreen,
    successSoft = JarvishSuccessGreenSoft,
    danger = JarvishEndRed,
    dangerSoft = JarvishEndRedSoft,
    pillActionBg = JarvishPillActionBg,
    pillActionContent = JarvishPillActionContent,
)

val StarkObsidianHudPalette = JarvishHudPalette(
    isDark = true,
    background = HudObsidianBg,
    surface = HudObsidianSurface,
    surfaceGlass = HudObsidianGlass,
    surfaceElevated = HudObsidianElevated,
    surfacePill = Color(0xE60B1526),
    accentCyan = HudNeonCyan,
    accentBlue = HudElectricBlue,
    accentGlow = Color(0xFF38BDF8),
    accentSoft = HudCyanSoft,
    glassBorder = HudCyanBorder,
    glassBorderStrong = HudCyanBorderStrong,
    divider = HudDivider,
    textPrimary = HudTextPrimary,
    textSecondary = HudTextSecondary,
    textMuted = HudTextMuted,
    assistantBubbleBg = Color(0xBF0B1629),
    userBubbleBg = Color(0xCC0D233E),
    success = Color(0xFF34D399),
    successSoft = Color(0x2610B981),
    danger = Color(0xFFF87171),
    dangerSoft = Color(0x2BEF4444),
    pillActionBg = Color(0xFF133152),
    pillActionContent = HudNeonCyan,
)

val LocalJarvishHudPalette = staticCompositionLocalOf { PearlWhiteHudPalette }

val JarvishHudColors: JarvishHudPalette
    @Composable get() = LocalJarvishHudPalette.current

private val JarvishLightColorScheme = lightColorScheme(
    primary = JarvishActionBlue,
    onPrimary = JarvishBackground,
    primaryContainer = JarvishBlueSoft,
    onPrimaryContainer = JarvishActionBlue,
    secondary = JarvishCyan,
    onSecondary = JarvishBackground,
    secondaryContainer = JarvishCyanSoft,
    onSecondaryContainer = JarvishTextPrimary,
    tertiary = JarvishCyanGlow,
    onTertiary = JarvishTextPrimary,
    background = JarvishBackground,
    onBackground = JarvishTextPrimary,
    surface = JarvishBackground,
    onSurface = JarvishTextPrimary,
    surfaceVariant = JarvishSurfaceVariant,
    onSurfaceVariant = JarvishTextSecondary,
    surfaceContainerLowest = JarvishBackground,
    surfaceContainerLow = JarvishSurfaceElevated,
    surfaceContainer = JarvishSurfaceVariant,
    surfaceContainerHigh = JarvishSurfaceVariant,
    surfaceContainerHighest = JarvishBorderLight,
    outline = JarvishBorderSubtle,
    outlineVariant = JarvishBorderLight,
    error = JarvishEndRed,
    onError = JarvishBackground,
    errorContainer = JarvishEndRedSoft,
    onErrorContainer = JarvishEndRed,
)

private val JarvishObsidianColorScheme = darkColorScheme(
    primary = HudNeonCyan,
    onPrimary = HudObsidianBg,
    primaryContainer = HudBlueSoft,
    onPrimaryContainer = HudNeonCyan,
    secondary = HudElectricBlue,
    onSecondary = HudTextPrimary,
    secondaryContainer = HudCyanSoft,
    onSecondaryContainer = HudTextPrimary,
    tertiary = Color(0xFF38BDF8),
    onTertiary = HudObsidianBg,
    background = HudObsidianBg,
    onBackground = HudTextPrimary,
    surface = HudObsidianSurface,
    onSurface = HudTextPrimary,
    surfaceVariant = HudObsidianElevated,
    onSurfaceVariant = HudTextSecondary,
    surfaceContainerLowest = HudObsidianBg,
    surfaceContainerLow = HudObsidianSurface,
    surfaceContainer = HudObsidianElevated,
    surfaceContainerHigh = Color(0xFF14243D),
    surfaceContainerHighest = Color(0xFF192D4B),
    outline = HudCyanBorderStrong,
    outlineVariant = HudCyanBorder,
    error = Color(0xFFF87171),
    onError = HudObsidianBg,
    errorContainer = Color(0x2BEF4444),
    onErrorContainer = Color(0xFFFCA5A5),
)

val JarvishShapes = Shapes(
    extraSmall = RoundedCornerShape(8.dp),
    small = RoundedCornerShape(12.dp),
    medium = RoundedCornerShape(20.dp),
    large = RoundedCornerShape(28.dp),
    extraLarge = RoundedCornerShape(32.dp),
)

@Composable
fun JarvishTheme(
    isHudDarkMode: Boolean = false,
    content: @Composable () -> Unit,
) {
    val palette = if (isHudDarkMode) StarkObsidianHudPalette else PearlWhiteHudPalette
    val colorScheme = if (isHudDarkMode) JarvishObsidianColorScheme else JarvishLightColorScheme

    CompositionLocalProvider(LocalJarvishHudPalette provides palette) {
        MaterialTheme(
            colorScheme = colorScheme,
            typography = JarvishTypography,
            shapes = JarvishShapes,
            content = content,
        )
    }
}
