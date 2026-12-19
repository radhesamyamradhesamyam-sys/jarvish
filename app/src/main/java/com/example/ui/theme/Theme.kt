package com.example.ui.theme

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.unit.dp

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

val JarvishShapes = Shapes(
    extraSmall = RoundedCornerShape(8.dp),
    small = RoundedCornerShape(12.dp),
    medium = RoundedCornerShape(20.dp),
    large = RoundedCornerShape(28.dp),
    extraLarge = RoundedCornerShape(32.dp),
)

@Composable
fun JarvishTheme(
    content: @Composable () -> Unit,
) {
    MaterialTheme(
        colorScheme = JarvishLightColorScheme,
        typography = JarvishTypography,
        shapes = JarvishShapes,
        content = content,
    )
}
