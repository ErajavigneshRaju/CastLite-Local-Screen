package com.example.ui.theme

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp

private val CastLocalDarkColorScheme = darkColorScheme(
    primary = TealSignal,
    onPrimary = TealSignalDark,
    primaryContainer = TealContainer,
    onPrimaryContainer = TealSignal,
    secondary = SkyAccent,
    onSecondary = ObsidianCanvas,
    secondaryContainer = SlateSurfaceHigh,
    onSecondaryContainer = FrostText,
    tertiary = AmberWaiting,
    onTertiary = ObsidianCanvas,
    tertiaryContainer = AmberContainer,
    onTertiaryContainer = AmberWaiting,
    error = CoralStop,
    onError = ObsidianCanvas,
    errorContainer = CoralContainer,
    onErrorContainer = CoralStop,
    background = ObsidianCanvas,
    onBackground = FrostText,
    surface = SlateSurface,
    onSurface = FrostText,
    surfaceVariant = SlateSurfaceHigh,
    onSurfaceVariant = MistText,
    surfaceContainerLowest = ObsidianCanvas,
    surfaceContainerLow = SlateSurface,
    surfaceContainer = SlateSurfaceHigh,
    surfaceContainerHigh = SlateSurfaceHighest,
    surfaceContainerHighest = SlateSurfaceHighest,
    outline = SlateHairline,
    outlineVariant = SlateHairline
)

private val CastLocalLightColorScheme = lightColorScheme(
    primary = TealSignalLight,
    onPrimary = Color.White,
    primaryContainer = TealContainerLight,
    onPrimaryContainer = TealSignalDark,
    secondary = TealSignalLight,
    onSecondary = Color.White,
    secondaryContainer = LightSurfaceHigh,
    onSecondaryContainer = LightInk,
    tertiary = Color(0xFFB45309),
    onTertiary = Color.White,
    tertiaryContainer = Color(0xFFFEF3C7),
    onTertiaryContainer = Color(0xFF92400E),
    error = CoralStopLight,
    onError = Color.White,
    errorContainer = CoralContainerLight,
    onErrorContainer = CoralStopLight,
    background = LightCanvas,
    onBackground = LightInk,
    surface = LightSurface,
    onSurface = LightInk,
    surfaceVariant = LightSurfaceHigh,
    onSurfaceVariant = LightMuted,
    outline = LightHairline,
    outlineVariant = LightHairline
)

private val CastLocalShapes = Shapes(
    small = RoundedCornerShape(10.dp),
    medium = RoundedCornerShape(16.dp),
    large = RoundedCornerShape(24.dp),
    extraLarge = RoundedCornerShape(28.dp)
)

@Composable
fun CastLocalTheme(
    // Commit to the distinctive dark studio-broadcast palette by default across phones & TVs.
    darkTheme: Boolean = true,
    content: @Composable () -> Unit
) {
    val colorScheme = if (darkTheme) CastLocalDarkColorScheme else CastLocalLightColorScheme

    MaterialTheme(
        colorScheme = colorScheme,
        typography = CastLocalTypography,
        shapes = CastLocalShapes,
        content = content
    )
}
