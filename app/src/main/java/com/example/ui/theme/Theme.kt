package com.example.ui.theme

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.unit.dp

private val JarvisHudColorScheme = darkColorScheme(
    primary = HudCyan,
    onPrimary = OnHudCyan,
    primaryContainer = HudCyanContainer,
    onPrimaryContainer = HudCyan,
    secondary = SignalEmerald,
    onSecondary = OnSignalEmerald,
    secondaryContainer = SignalEmeraldContainer,
    onSecondaryContainer = SignalEmerald,
    tertiary = TelemetryAmber,
    onTertiary = OnTelemetryAmber,
    tertiaryContainer = TelemetryAmberContainer,
    onTertiaryContainer = TelemetryAmber,
    background = ObsidianBackground,
    onBackground = TextPrimary,
    surface = ObsidianSurface,
    onSurface = TextPrimary,
    surfaceVariant = CarbonContainer,
    onSurfaceVariant = TextSecondary,
    surfaceContainerLowest = ObsidianBackground,
    surfaceContainerLow = ObsidianSurface,
    surfaceContainer = CarbonContainer,
    surfaceContainerHigh = CarbonContainerHigh,
    surfaceContainerHighest = CarbonContainerHigh,
    outline = CarbonOutline,
    outlineVariant = CarbonOutlineVariant,
    error = ClutchCrimson,
    onError = OnClutchCrimson,
    errorContainer = ClutchCrimsonContainer,
    onErrorContainer = ClutchCrimson,
)

val JarvisShapes = Shapes(
    small = RoundedCornerShape(10.dp),
    medium = RoundedCornerShape(16.dp),
    large = RoundedCornerShape(22.dp),
    extraLarge = RoundedCornerShape(28.dp),
)

@Composable
fun JarvisAirTheme(
    content: @Composable () -> Unit,
) {
    MaterialTheme(
        colorScheme = JarvisHudColorScheme,
        typography = Typography,
        shapes = JarvisShapes,
        content = content,
    )
}
